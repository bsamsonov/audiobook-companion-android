package com.bvs.audiobookcompanion;

import java.util.ArrayList;
import java.util.List;

final class TocTree {
    static final class Node {
        final TocEntry entry;
        final Node parent;
        final int depth;
        boolean hasChildren, expanded;

        Node(TocEntry entry, Node parent) {
            this.entry = entry;
            this.parent = parent;
            depth = parent == null ? 0 : parent.depth + 1;
        }
    }

    private final List<Node> nodes = new ArrayList<>();
    final Node current;

    TocTree(List<TocEntry> entries, int currentBlock) {
        Node previous = null, active = null;
        for (TocEntry entry : entries) {
            Node parent = previous;
            while (parent != null && parent.entry.level >= entry.level) parent = parent.parent;
            Node node = new Node(entry, parent);
            if (parent != null) parent.hasChildren = true;
            if (entry.block <= currentBlock) active = node;
            nodes.add(node);
            previous = node;
        }
        current = active;
        for (Node node : nodes) {
            node.expanded = node.parent == null && node.hasChildren;
        }
        for (Node node = current; node != null; node = node.parent) {
            node.expanded = node.hasChildren;
        }
    }

    void toggle(Node node) {
        if (node.hasChildren) node.expanded = !node.expanded;
    }

    List<Node> visible() {
        List<Node> visible = new ArrayList<>();
        Node collapsed = null;
        for (Node node : nodes) {
            if (collapsed != null && node.depth > collapsed.depth) continue;
            visible.add(node);
            collapsed = node.hasChildren && !node.expanded ? node : null;
        }
        return visible;
    }
}
