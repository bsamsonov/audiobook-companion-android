#!/usr/bin/env python3
"""Aligns an audiobook (audio files in playing order) with the text of its e-book.

Writes a sync map: for each book word heard in the audio, the audio file, the time and the word's
position in the book (block index and UTF-16 offset in the block, as the app's parser sees it).

    tools/align_book.py BOOK.epub CH01.mp3 CH02.mp3 ... -o BOOK.sync.tsv --model ggml-small.bin

The book is read by the app's own parser (BookText, built by `app/build.sh test`), so positions match
the app exactly. Speech is recognised with whisper.cpp (`whisper-cli`); transcripts are cached next to
the output, so a second run only redoes the alignment.

How: book words and recognised words are lowercased and stripped of punctuation. 4-grams that occur
once in the book anchor the alignment; the longest chain of anchors that goes forward in both
sequences is kept, and the words between two anchors are matched with difflib.
"""

import argparse
import bisect
import difflib
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
CLASSES = os.path.join(HERE, '..', 'app', 'build', 'test')
WORD = re.compile(r"\w+(?:['’]\w+)*")
N = 4  # anchor n-gram length
GAP = 5000  # longest gap between anchors (in words) that is still matched word by word


def norm(word):
    return word.lower().replace('’', "'")


def unescape(text):
    return re.sub(r'\\(.)', lambda m: {'t': '\t', 'n': '\n'}.get(m.group(1), m.group(1)), text)


def utf16(text, i):
    return i if text.isascii() else len(text[:i].encode('utf-16-le')) // 2


def read_book(path):
    """Returns (title, [(word, block, offset)]) using the app's parser."""
    if path.endswith('.tsv'):
        lines = open(path, encoding='utf-8').read().split('\n')
    else:
        out = subprocess.run(['java', '-cp', CLASSES, 'com.bvs.audiobookcompanion.BookText', path],
                             check=True, capture_output=True)
        lines = out.stdout.decode('utf-8').split('\n')
    title = lines[0][1:].split('\t')[0]
    words = []
    for line in lines[1:]:
        if line.startswith('#sentences'):
            break
        if not line:
            continue
        block, _kind, text = line.split('\t', 2)
        text = unescape(text)
        for m in WORD.finditer(text):
            words.append((norm(m.group()), int(block), utf16(text, m.start())))
    return title, words


def audio_fingerprint(path):
    """Hash of the first and last megabyte and the size: tells apart files of the same name and size."""
    h = hashlib.sha1(str(os.path.getsize(path)).encode())
    with open(path, 'rb') as f:
        h.update(f.read(1 << 20))
        f.seek(max(0, os.path.getsize(path) - (1 << 20)))
        h.update(f.read())
    return h.hexdigest()


def transcribe(audio, cache, cli, model, threads):
    """Returns [(word, ms)] for one audio file; whisper JSON is cached by file name and size."""
    key = hashlib.sha1(f'{os.path.basename(audio)}:{os.path.getsize(audio)}:{os.path.basename(model)}'
                       .encode()).hexdigest()[:12]
    stem = os.path.join(cache, os.path.splitext(os.path.basename(audio))[0] + '.' + key)
    fingerprint = audio_fingerprint(audio)
    if os.path.exists(stem + '.json') and os.path.exists(stem + '.src'):
        if open(stem + '.src').read() != fingerprint:
            os.remove(stem + '.json')  # same name and size, other audio
    if not os.path.exists(stem + '.json'):
        with tempfile.TemporaryDirectory() as tmp:
            wav = os.path.join(tmp, 'a.wav')
            subprocess.run(['ffmpeg', '-loglevel', 'error', '-y', '-i', audio, '-ar', '16000', '-ac', '1', wav],
                           check=True)
            print(f'  recognising {os.path.basename(audio)}', file=sys.stderr, flush=True)
            subprocess.run([cli, '-m', model, '-l', 'en', '-t', str(threads), '-ojf', '-of', stem + '.part', '-f', wav],
                           check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            os.replace(stem + '.part.json', stem + '.json')
    with open(stem + '.src', 'w') as f:
        f.write(fingerprint)
    data = json.load(open(stem + '.json', encoding='utf-8', errors='replace'))
    words, current, start = [], '', 0
    for segment in data['transcription']:
        for token in segment['tokens']:
            text = token['text']
            if text.startswith('[_'):
                continue
            if text.startswith(' ') and current:
                words.extend((norm(w), start) for w in WORD.findall(current))
                current = ''
            if not current.strip():
                start = token['offsets']['from']
            current += text
        # a segment ends a word: the next one may start without a space
        words.extend((norm(w), start) for w in WORD.findall(current))
        current = ''
    if current:
        words.extend((norm(w), start) for w in WORD.findall(current))
    duration = 0
    if data['transcription']:
        duration = data['transcription'][-1]['offsets']['to']
    return words, duration


def anchors(heard, book):
    """Pairs (i, j): heard[i:i+N] equals book[j:j+N] and that 4-gram occurs once in the book;
    the longest chain increasing in both i and j."""
    counts, where = {}, {}
    for j in range(len(book) - N + 1):
        gram = tuple(book[j:j + N])
        counts[gram] = counts.get(gram, 0) + 1
        where[gram] = j
    pairs = []
    for i in range(len(heard) - N + 1):
        gram = tuple(heard[i:i + N])
        if counts.get(gram) == 1:
            pairs.append((i, where[gram]))
    # longest strictly increasing subsequence by j (pairs are already increasing by i)
    tails, tail_index, previous = [], [], [-1] * len(pairs)
    for k, (_, j) in enumerate(pairs):
        p = bisect.bisect_left(tails, j)
        if p == len(tails):
            tails.append(j)
            tail_index.append(k)
        else:
            tails[p] = j
            tail_index[p] = k
        previous[k] = tail_index[p - 1] if p else -1
    chain, k = [], tail_index[-1] if tail_index else -1
    while k >= 0:
        chain.append(pairs[k])
        k = previous[k]
    return chain[::-1]


def align(heard, book):
    """Returns matched pairs (i, j), increasing in both."""
    matched, last_i, last_j = [], 0, 0
    for i, j in anchors(heard, book) + [(len(heard), len(book))]:
        if i < last_i or j < last_j:
            continue  # overlaps the previous anchor's n-gram
        first, end = last_i == 0, i == len(heard)
        if first and not end:  # before the first anchor: only the book just before it
            last_j = max(last_j, j - 2 * (i - last_i) - 10)
        if end and not first:  # after the last anchor: only the book just after it
            j = min(j, last_j + 2 * (i - last_i) + 10)
        a, b = heard[last_i:i], book[last_j:j]
        if a and b and len(a) <= GAP and len(b) <= GAP:
            sm = difflib.SequenceMatcher(None, a, b, autojunk=False)
            small = len(a) <= 10 and len(b) <= 10 and not (first or end)
            for block in sm.get_matching_blocks():
                if block.size >= 2 or small:  # a lone common word in a long gap is chance
                    matched.extend((last_i + block.a + k, last_j + block.b + k) for k in range(block.size))
        if i < len(heard):
            matched.extend((i + k, j + k) for k in range(N))
        last_i, last_j = i + N, j + N
    return matched


def main():
    ap = argparse.ArgumentParser(description=__doc__.split('\n')[0])
    ap.add_argument('book', help='EPUB / FB2 / FB2.ZIP, or a TSV made by BookText')
    ap.add_argument('audio', nargs='+', help='audio files in playing order')
    ap.add_argument('-o', '--output', required=True)
    ap.add_argument('--model', default=os.environ.get('WHISPER_MODEL'), help='whisper.cpp ggml model (or $WHISPER_MODEL)')
    ap.add_argument('--cli', default=os.environ.get('WHISPER_CLI', 'whisper-cli'), help='whisper-cli (or $WHISPER_CLI)')
    ap.add_argument('--threads', type=int, default=os.cpu_count())
    ap.add_argument('--cache', help='folder for transcripts (default: OUTPUT.cache)')
    args = ap.parse_args()
    if not args.model:
        ap.error('--model or $WHISPER_MODEL is required')
    if not shutil.which(args.cli):
        ap.error(f'{args.cli} not found; set --cli or $WHISPER_CLI')
    cache = args.cache or args.output + '.cache'
    os.makedirs(cache, exist_ok=True)

    title, book = read_book(args.book)
    print(f'{title}: {len(book)} words', file=sys.stderr)
    heard, files = [], []
    for n, audio in enumerate(args.audio):
        words, duration = transcribe(audio, cache, args.cli, args.model, args.threads)
        files.append((os.path.basename(audio), duration))
        heard.extend((w, n, ms) for w, ms in words)

    pairs = align([w for w, _, _ in heard], [w for w, _, _ in book])
    with open(args.output, 'w', encoding='utf-8', newline='\n') as out:
        out.write(f'#sync\t1\n#book\t{title}\t{len(book)}\n')
        for name, duration in files:
            out.write(f'#audio\t{name}\t{duration}\n')
        for i, j in pairs:
            _, n, ms = heard[i]
            _, block, offset = book[j]
            out.write(f'{n}\t{ms}\t{block}\t{offset}\n')

    for n, (name, _) in enumerate(files):
        total = sum(1 for _, f, _ in heard if f == n)
        mine = [j for i, j in pairs if heard[i][1] == n]
        span = f'book words {mine[0]}..{mine[-1]}' if mine else 'not found in the book'
        share = len(mine) / total if total else 0
        print(f'{name}: {len(mine)}/{total} heard words matched ({share:.0%}), {span}', file=sys.stderr)


if __name__ == '__main__':
    main()
