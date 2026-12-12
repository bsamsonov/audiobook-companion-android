package com.bvs.audiobookcompanion;

/**
 * The "recorded" cases repeat word for word the way the engine cut and repeated the phrases around real pauses of the player.
 * The sentences themselves are made up.
 */
public class OverlapFilterTest {
    private static int fail;

    private static void check(String name, String got, String want) {
        if (got.trim().equals(want)) return;
        fail++;
        System.out.println("FAIL " + name + "\n  got  [" + got.trim() + "]\n  want [" + want + "]");
    }

    private static OverlapFilter after(String... phrases) {
        OverlapFilter f = new OverlapFilter();
        for (String p : phrases) check("not armed", f.finished(p), p.trim());
        return f;
    }

    public static void main(String[] args) {
        // recorded, 273 s
        OverlapFilter f = after("Soon the older gardeners return by narrow pathways, like a flock of geese, The king and the Baker Paul.");
        f.arm("");
        check("273 hidden 1", f.progress(" The."), "");
        check("273 hidden 2", f.progress(" The king and the."), "");
        check("273 hidden 3", f.progress(" The king and the Baker, Paul."), "");
        check("273 shown", f.progress(" The king and the Baker Paul Walk between the."), "Walk between the.");
        check("273 finished", f.finished(" The king and the Baker Paul Walk between the orchard and the Lake on their strip of gravel Carrying the basket."),
                "Walk between the orchard and the Lake on their strip of gravel Carrying the basket.");
        check("273 next", f.finished(" The king begins to water the young roses."), "The king begins to water the young roses.");

        // recorded, 328 s
        f = after("The boy, Boy, I should add, having lost it and his, the boy replies.", "Not far away, a Lighthouse.");
        f.arm("");
        check("328 hidden", f.progress(" Not far a."), "");
        check("328 finished", f.finished(" Not far away, a Lighthouse was always."), "was always.");

        // a real repeat without a pause stays
        f = after("Not far away, a Lighthouse.");
        check("no pause", f.finished("Not far away, a Lighthouse was always."), "Not far away, a Lighthouse was always.");

        // no rewind: nothing is removed
        f = after("He looked at the door.", "Then he said nothing.");
        f.arm("");
        check("no rewind", f.finished("He said that the door was open."), "He said that the door was open.");
        f = after("It was the end of the road.");
        f.arm("");
        check("lone word", f.finished("Road signs were gone."), "Road signs were gone.");
        f = after("He looked at the.");
        f.arm("");
        check("lone short word", f.finished("The door was open."), "The door was open.");

        // recognized differently the second time, the first word is cut
        f = after("But starts to paint carefully. The varnish she buys is a greenish shade different from the rest");
        f.arm("");
        check("fuzzy", f.finished("nish she buys as a greenish shade different from the rest of the garden fence."), "of the garden fence.");

        // the last word before the break was cut
        f = after("the varnish she bu");
        f.arm("");
        check("cut word is not lost", f.finished("varnish she buys is a greenish shade"), "buys is a greenish shade");

        // rewound far: several phrases are repeats
        f = after("One morning the old captain went down to the harbour.", "Nobody was waiting for him there.", "He lit his pipe and sat.");
        f.arm("");
        check("far 1", f.finished("One morning the old captain went down to the harbour."), "");
        check("far 2", f.finished("Nobody was waiting for him there."), "");
        check("far 3", f.finished("He lit his pipe and sat. The sea was calm."), "The sea was calm.");
        if (f.isArmed()) check("disarmed", "armed", "disarmed");

        // recorded: the first phrase of the repeat is too short to be sure
        String[] oak = {"Old stone garden wall, though it is around the Pond between the two gates, making them one one place.",
                "An oak, A Baker with apples and bread, awaits the king up on the terrace.",
                "Soon the older gardeners return by narrow pathways like a flock of geese,"};
        f = after(oak);
        f.arm("");
        check("short 1", f.finished(" Making them."), "");
        check("short hidden", f.progress(" One one place?"), "");
        check("short 2", f.finished(" One, one place An Oak."), "");
        check("short 3", f.finished(" A Baker with apples and bread awaits the king up on the terrace."), "");
        check("short 4", f.finished(" Soon the older gardeners return by narrow pathways like a flock of geese, The king."), "The king.");
        check("short nothing left", f.flush(), "");

        // a short phrase that only looked like a repeat is not lost
        f = after(oak);
        f.arm("");
        check("new short 1", f.finished(" The king."), "");
        check("new short shown", f.progress(" He wore a heavy golden chain."), "The king. He wore a heavy golden chain.");
        check("new short 2", f.finished(" He wore a heavy golden chain."), "The king. He wore a heavy golden chain.");
        check("new short 3", f.finished(" The king."), "The king.");
        f = after(oak);
        f.arm("");
        check("short at the end 1", f.finished(" Making them."), "");
        check("short at the end 2", f.flush(), "Making them.");
        check("short at the end 3", f.flush(), "");

        // Armed again while a short phrase is held: it is given out, then the sound goes on from anywhere.
        String[][] again = {
                // held, the next phrase, what is left of it
                {" The king.", " He wore a heavy golden chain.", "He wore a heavy golden chain."},          // after it
                {" The king.", " King Matthew wore a chain.", "King Matthew wore a chain."},
                {" The king.", " The king. He wore a chain.", "The king. He wore a chain."},              // from it: a repeat stays
                {" The king up.", " King up. He wore a chain.", "King up. He wore a chain."},                    // from inside it
                {" The king.", " like a flock of geese, The king. He wore a chain.", "The king. He wore a chain."},  // from before it
                {" The king.", " Of geese, The king. He wore a chain.", "The king. He wore a chain."},
                {" The king.", " Soon the older gardeners return by", ""},
                {" Making them.", " One, one place An Oak.", ""},                                         // it was a repeat
                {" Making them.", " between the two gates, making them", ""},
                {" Making them.", " the older gardeners return by narrow pathways like a flock of geese, watching them closely.",
                        "watching them closely."},
        };
        for (String[] c : again) {
            f = after(oak);
            check("again, nothing held", f.arm(""), "");
            check("again, held", f.finished(c[0]), "");
            check("again, given out", f.arm(""), c[0].trim());
            check("again, next:" + c[1], f.finished(c[1]), c[2]);
        }

        // the narrator's own repeat of one word
        f = after("No one opened the door.");
        f.arm("");
        check("one word 1", f.finished("No."), "");
        check("one word 2", f.arm(""), "No.");
        check("one word 3", f.finished("No, she said."), "No, she said.");

        // paused again in the middle of the repeat that follows a held phrase
        f = after(oak);
        f.arm("");
        check("third pause 1", f.finished(" The king."), "");
        check("third pause 2", f.arm(""), "The king.");
        check("third pause 3", f.progress(" like a flock"), "");
        check("third pause 4", f.arm(" like a flock"), "");
        check("third pause 5", f.finished(" like a flock of geese, The king. He wore a chain."), "The king. He wore a chain.");

        // the words shown before the second pause stay, even if they look like the held ones or like known text
        f = after(oak);
        f.arm("");
        check("shown 1", f.finished(" The king."), "");
        check("shown 2", f.arm(" The king wore a heavy"), "The king.");
        check("shown 3", f.finished(" The king wore a heavy golden chain."), "The king wore a heavy golden chain.");
        f = after("He stood in the middle of the road and waited.", "Nobody moved.", "Then the door opened.");
        f.arm("");
        check("shown 4", f.finished("Nobody moved."), "");
        check("shown 5", f.progress("In the middle of"), "Nobody moved. In the middle of");
        check("shown 6", f.arm("In the middle of"), "Nobody moved.");
        check("shown 7", f.finished("In the middle of."), "In the middle of.");
        f = after("The judge told the guards to take him away without delay.", "The room fell silent.");
        f.arm("");
        check("shown 8", f.finished("Take him away."), "");
        check("shown 9", f.arm("Take him away"), "Take him away.");
        check("shown 10", f.finished("Take him away now!"), "Take him away now!");
        f = after("I saw her disappear.", "Nobody moved.");
        f.arm("");
        check("shown 11", f.finished("I saw her."), "");
        check("shown 12", f.arm(""), "I saw her.");
        check("shown 13", f.finished("I never saw her leave."), "I never saw her leave.");

        f = after("He yelled stop.", "Stop!");
        f.arm("");
        check("shown 14", f.finished("He yelled stop."), "");
        check("shown 15", f.progress("Stop! Stop the"), "Stop the");
        check("shown 16", f.arm("Stop! Stop the"), "He yelled stop.");
        check("shown 17", f.finished("Stop! Stop the car!"), "Stop! Stop the car!");
        f = after("Nobody moved.", "Then the door opened.");
        f.arm("");
        check("shown 18", f.finished("Then the door."), "");
        check("shown 19", f.arm("opened. The door opened."), "Then the door.");
        check("shown 20", f.finished("opened. The door opened."), "opened. The door opened.");

        // paused in the phrase after a held one
        f = after(oak);
        f.arm("");
        check("held and pending 1", f.finished(" The king."), "");
        check("held and pending 2", f.arm(" He wore a heavy"), "The king.");
        check("held and pending 3", f.finished(" He wore a heavy wore a heavy golden chain."), "He wore a heavy golden chain.");

        // the same at the very end of the known text
        f = after("The old captain ordered everyone in the room to leave before sunset.");
        f.arm("");
        check("similar at the end 1", f.finished("The old captain."), "");
        check("similar at the end 2", f.finished("Ordered everyone in the room to stay until sunset."),
                "The old captain. Ordered everyone in the room to stay until sunset.");

        // a held phrase does not take new words away only because they are similar
        f = after("The old captain ordered everyone in the room to leave before sunset.", "Nobody moved.");
        f.arm("");
        check("similar 1", f.finished("The old captain."), "");
        check("similar 2", f.finished("Ordered everyone in the room to stay until sunset."),
                "The old captain. Ordered everyone in the room to stay until sunset.");

        // a short phrase closed with the words from before the pause
        f = after(oak);
        f.arm("The king and");
        check("held pivot 1", f.finished(" The king and a flock."), "");
        check("held pivot 2", f.finished(" Of geese, the king and the Baker."), "The king and the Baker.");

        // the pause is inside a phrase the engine did not close
        f = after("Nobody was waiting for him there.");
        f.arm("He lit his pipe and sat.");
        check("inside 1", f.progress("He lit his pipe and sat."), "He lit his pipe and sat.");
        check("inside 2", f.progress("He lit his pipe and sat. His pipe and"), "He lit his pipe and sat.");
        check("inside 3", f.finished("He lit his pipe and sat. His pipe and sat. The sea was calm."), "He lit his pipe and sat. The sea was calm.");
        check("inside next", f.finished("The sea was calm."), "The sea was calm.");

        // the engine closes the phrase from before the pause only after the sound resumed
        f = after("Nobody was waiting for him there.");
        f.arm("He lit his pipe and sat");
        check("late 1", f.finished("He lit his pipe and sat."), "He lit his pipe and sat.");
        check("late 2", f.finished("Pipe and sat. The sea was calm."), "The sea was calm.");

        // paused twice in a row
        f = after("Nobody was waiting for him there.");
        f.arm("");
        f.progress("for him");
        f.arm("for him");
        check("twice", f.finished("For him there. The sea was calm."), "The sea was calm.");

        // paused again after the repeat is over, and the new words are like something said long before
        f = after("Then the door opened. She closed the heavy iron gate quietly.", "Nobody moved at all.", "Then the door opened.");
        f.arm("");
        check("again 1", f.finished("Nobody moved at all."), "");
        check("again 2", f.progress("Then the door opened. She closed the heavy iron gate"), "She closed the heavy iron gate");
        f.arm("Then the door opened. She closed the heavy iron gate");
        check("again 3", f.progress("Then the door opened. She closed the heavy iron gate"), "She closed the heavy iron gate");
        check("again 4", f.finished("Then the door opened. She closed the heavy iron gate quietly."), "She closed the heavy iron gate quietly.");

        // paused again between phrases while a short one is held: the whole end of the known text counts again
        f = after("The boats came back with empty nets that morning.", "Nobody on the pier said a single word.", "He lit his pipe.");
        f.arm("");
        check("between 1", f.finished("Nobody on the pier said a single word."), "");
        check("between 2", f.finished("He lit."), "");
        check("between 3", f.arm(""), "He lit.");
        check("between 4", f.finished("Nobody on the pier said a single word."), "");
        check("between 5", f.finished("He lit his pipe. The sea was calm."), "The sea was calm.");

        // nothing is known yet
        f = new OverlapFilter();
        f.arm("");
        check("empty", f.finished("The sea was calm."), "The sea was calm.");
        check("blank", f.finished(""), "");

        // a long book: the memory is limited, the filter still works
        f = new OverlapFilter();
        for (int i = 0; i < 2000; i++) f.finished("word" + i + " and more" + i);
        f.arm("");
        check("long", f.finished("more1998 word1999 and more1999 the end"), "the end");

        // the oldest words go while the filter is in the middle of a long repeat
        f = new OverlapFilter();
        for (int i = 0; i < 400; i++) f.finished("w" + i);
        f.arm("p1 p2 p3 p4 p5");
        check("trim 1", f.finished("p1 p2 p3 p4 p5 w385 w386 w387 w388 w389 w390"), "p1 p2 p3 p4 p5");
        check("trim 2", f.finished("w391 w392 w393 w394 w395"), "");

        System.out.println(fail == 0 ? "OverlapFilterTest: OK" : fail + " failed");
        if (fail > 0) System.exit(1);
    }
}
