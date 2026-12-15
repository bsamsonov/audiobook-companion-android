package com.bvs.audiobookcompanion;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsetsController;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/** The table of contents over the whole screen: a tree, the chapter being heard marked, when each one starts on the right. */
final class TocDialog {
    private TocDialog() {}

    static Dialog show(Activity a, List<TocEntry> toc, int currentBlock, Function<TocEntry, String> timeOf,
                       Consumer<TocEntry> go) {
        TocTree tree = new TocTree(toc, currentBlock);
        // Day and night come with the resources of the screen
        Dialog dialog = new Dialog(a, android.R.style.Theme_DeviceDefault_DayNight);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setTitle(R.string.contents);
        int background = a.getColor(R.color.background), text = a.getColor(R.color.text);
        int divider = 0x40000000 | (text & 0x00FFFFFF);

        LinearLayout content = new LinearLayout(a);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setBackgroundColor(background);
        content.setFitsSystemWindows(true);   // as the screen under it: the bars are padded here

        LinearLayout header = new LinearLayout(a);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setMinimumHeight(Ui.dp(a, 64));
        header.setPaddingRelative(0, 0, Ui.dp(a, 12), 0);
        header.setBackgroundColor(a.getColor(R.color.surface));
        TextView back = label(a, 28, a.getColor(R.color.accent));
        back.setGravity(Gravity.CENTER);
        back.setText("←");
        back.setContentDescription(a.getText(R.string.back));
        back.setBackground(ripple(divider, null));
        back.setOnClickListener(v -> dialog.dismiss());
        back.setFocusable(true);
        header.addView(back, Ui.dp(a, 56), MATCH_PARENT);
        TextView heading = label(a, 22, text);
        heading.setText(R.string.contents);
        heading.setAccessibilityHeading(true);
        header.addView(heading, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
        content.addView(header, MATCH_PARENT, WRAP_CONTENT);

        ListView list = new ListView(a);
        list.setDivider(new ColorDrawable(divider));
        list.setDividerHeight(Ui.dp(a, 1));
        list.setSelector(new ColorDrawable(Color.TRANSPARENT));
        list.setItemsCanFocus(true);
        Ui.scrollbar(list, text);
        List<TocTree.Node> initial = tree.visible();
        BaseAdapter rows = new BaseAdapter() {
            private List<TocTree.Node> visible = initial;

            @Override public int getCount() { return visible.size(); }
            @Override public TocTree.Node getItem(int index) { return visible.get(index); }
            @Override public long getItemId(int index) { return index; }

            @Override public View getView(int index, View recycled, ViewGroup parent) {
                ChapterRow row = recycled == null ? new ChapterRow(a, divider) : (ChapterRow) recycled;
                TocTree.Node node = getItem(index);
                row.bind(node, timeOf.apply(node.entry), node == tree.current, () -> {
                    tree.toggle(node);
                    visible = tree.visible();
                    notifyDataSetChanged();
                }, () -> {
                    dialog.dismiss();
                    go.accept(node.entry);
                });
                return row;
            }
        };
        list.setAdapter(rows);
        content.addView(list, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1));

        int selected = initial.indexOf(tree.current);
        if (selected >= 0) {
            list.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                                     int oldLeft, int oldTop, int oldRight, int oldBottom) {
                    if (bottom <= top) return;
                    list.removeOnLayoutChangeListener(this);
                    int third = (bottom - top) / 3;
                    list.post(() -> list.setSelectionFromTop(selected, third));   // not inside the layout pass
                }
            });
        }

        Window window = dialog.getWindow();
        window.setBackgroundDrawable(new ColorDrawable(background));
        window.setStatusBarColor(background);
        window.setNavigationBarColor(background);
        dialog.setContentView(content);
        window.setLayout(MATCH_PARENT, MATCH_PARENT);
        dialog.show();
        boolean night = (a.getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        int bars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        window.getInsetsController().setSystemBarsAppearance(night ? 0 : bars, bars);
        return dialog;
    }

    private static TextView label(Context context, int sizeSp, int color) {
        TextView view = new TextView(context);
        view.setTextSize(sizeSp);
        view.setTextColor(color);
        view.setSingleLine(true);
        view.setEllipsize(TextUtils.TruncateAt.END);
        return view;
    }

    private static RippleDrawable ripple(int color, ColorDrawable content) {
        return new RippleDrawable(ColorStateList.valueOf(color), content, new ColorDrawable(Color.WHITE));
    }

    private static final class ChapterRow extends LinearLayout {
        private final TextView marker, title, time;
        private final int rippleColor;

        ChapterRow(Context context, int rippleColor) {
            super(context);
            this.rippleColor = rippleColor;
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(Ui.dp(context, 56));
            marker = label(context, 20, context.getColor(R.color.accent));
            marker.setGravity(Gravity.CENTER);
            marker.setBackground(ripple(rippleColor, null));
            addView(marker, Ui.dp(context, 48), MATCH_PARENT);
            title = label(context, 20, context.getColor(R.color.text));
            addView(title, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
            time = label(context, 16, context.getColor(R.color.muted));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT);
            params.setMarginStart(Ui.dp(context, 12));
            addView(time, params);
        }

        void bind(TocTree.Node node, String start, boolean active, Runnable toggle, Runnable go) {
            Context context = getContext();
            setPaddingRelative(Ui.dp(context, 20 * Math.min(node.depth, 6)), Ui.dp(context, 4),
                    Ui.dp(context, 12), Ui.dp(context, 4));
            setOnClickListener(v -> go.run());
            setFocusable(true);
            marker.setText(node.hasChildren ? (node.expanded ? "▾" : "▸") : "•");
            marker.setOnClickListener(node.hasChildren ? v -> toggle.run() : null);
            marker.setClickable(node.hasChildren);
            marker.setFocusable(node.hasChildren);
            marker.setImportantForAccessibility(node.hasChildren ? IMPORTANT_FOR_ACCESSIBILITY_YES : IMPORTANT_FOR_ACCESSIBILITY_NO);
            marker.setContentDescription(node.hasChildren
                    ? context.getString(node.expanded ? R.string.toc_collapse : R.string.toc_expand, node.entry.title)
                    : null);
            // Bold alone is not enough: with the system "bold font" on, normal text is already bold.
            setBackground(ripple(rippleColor, active ? new ColorDrawable(context.getColor(R.color.selected)) : null));
            Typeface weight = active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT;
            title.setTypeface(weight);
            title.setText(node.entry.title);
            time.setTypeface(weight);
            time.setText(start);
        }
    }
}
