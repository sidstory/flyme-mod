"""Exercise recents geometry without an Android SDK or launcher process."""

from pathlib import Path
import subprocess
import tempfile


root = Path(__file__).resolve().parents[1]
source = root / 'app/src/main/java/com/smice/flymemod/StackedRecentsGeometry.java'
harness = r'''
package com.smice.flymemod;

final class StackedRecentsGeometryCheck {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void near(float actual, float expected, String message) {
        check(Math.abs(actual - expected) < .0001f, message + ": " + actual + " != " + expected);
    }

    public static void main(String[] args) {
        float width = 800f, anchor = 540f, inset = 24f;
        near(StackedRecentsGeometry.offset(0f, width, anchor, inset), 0f, "focused center");
        near(StackedRecentsGeometry.scale(0f), 1f, "focused scale");
        float previous = 0f, previousGap = Float.POSITIVE_INFINITY;
        for (int i = 1; i <= 4; i++) {
            float offset = StackedRecentsGeometry.offset(-i, width, anchor, inset);
            float gap = previous - offset;
            check(gap > 0f && gap < previousGap, "rear strips must progressively narrow");
            check(anchor + offset >= inset, "rear centers must stay inside display");
            check(StackedRecentsGeometry.scale(-i) < StackedRecentsGeometry.scale(1 - i),
                    "rear cards subtly recede");
            check(StackedRecentsGeometry.dimAmount(-i) > StackedRecentsGeometry.dimAmount(1 - i),
                    "rear cards must progressively darken");
            previous = offset;
            previousGap = gap;
        }
        for (int i = 0; i <= 3; i++) {
            near(StackedRecentsGeometry.alpha(-i) * StackedRecentsGeometry.leftEdgeVisibility(-i),
                    1f, "visible rear snapshots must stay opaque");
        }
        near(StackedRecentsGeometry.leftEdgeVisibility(-4f), 0f, "retire distant cards");
        near(StackedRecentsGeometry.leftEdgeVisibility(-3.5f), .5f, "smooth retirement");
        StackedRecentsGeometry.Projection projection = new StackedRecentsGeometry.Projection();
        for (int i = -600; i <= 600; i++) {
            float distance = i / 100f;
            projection.update(distance, width, anchor, inset);
            near(projection.scale, StackedRecentsGeometry.scale(distance), "cached scale");
            near(projection.offset, StackedRecentsGeometry.offset(distance, width, anchor, inset),
                    "cached position");
            near(projection.opacity, StackedRecentsGeometry.alpha(distance)
                    * StackedRecentsGeometry.leftEdgeVisibility(distance), "cached opacity");
            near(projection.title, StackedRecentsGeometry.titleVisibility(distance), "cached title");
            near(projection.blur, 0f, "snapshots must stay sharp");
            check(!projection.update(distance, width, anchor, inset), "reuse identical projection");
            if (distance >= 0f) {
                check(projection.scale >= 1f && projection.scale <= 1.015f,
                        "right cards grow only slightly with a bounded scale");
                if (distance > 0f) check(projection.scale > 1f, "right cards are larger than focus");
                near(projection.offset, width * .72f * distance, "regular right page spacing");
            }
            check(Float.isFinite(projection.offset) && projection.scale >= .94f && projection.scale <= 1.015f,
                    "bounded projection with subtle depth scaling");
            float dim = StackedRecentsGeometry.dimAmount(distance);
            check(dim >= 0f && dim <= .28f, "bounded brightness change");
            if (distance >= 1f) near(dim, 0f, "right cards retain brightness");
            if (distance == 0f) near(dim, .04f, "focused card slightly darker than right card");
            if (distance > 0f && distance < 1f) check(dim > 0f && dim < .04f,
                    "smooth brightness transition from focus to right");
        }
        check(projection.update(0f, 200f, 100f, inset), "resize invalidates projection");
        check(projection.update(0f, 200f, 100f, 12f), "inset invalidates projection");
        near(StackedRecentsGeometry.offset(-.0000001f, width, anchor, inset), 0f,
                "continuous left handoff");
        near(StackedRecentsGeometry.offset(.0000001f, width, anchor, inset), 0f,
                "continuous right handoff");
        near(StackedRecentsGeometry.entryScale(.8f, 1f, .9f, 0f, 1f), 1f, "entry start");
        near(StackedRecentsGeometry.entryScale(.8f, 1f, .9f, 1f, 1f), .72f, "entry end");
        near(StackedRecentsGeometry.entryScale(.8f, 1f, .9f, 1f, 0f), .8f, "fullscreen exit");
        float translation = StackedRecentsGeometry.translationForCenter(540f, 100f, 20f,
                width, 50f, .9f);
        near(100f - 20f + translation + 50f + (width * .5f - 50f) * .9f,
                540f, "non-central pivot preserves card center");
        check(StackedRecentsGeometry.previousPage(0, 0, 3) == 1, "show previous app on entry");
        check(StackedRecentsGeometry.previousPage(0, 2, 3) == -1, "keep explicit selection");
        check(StackedRecentsGeometry.previousPage(0, 0, 1) == -1, "single task entry");
        for (int count = 2; count <= 8; count++) {
            for (int current = 0; current < count; current++) {
                for (int removed = 0; removed < count; removed++) {
                    int focus = StackedRecentsGeometry.dismissFocus(current, removed, count);
                    check(focus >= 0 && focus < count && focus != removed,
                            "dismiss must select a surviving task");
                    if (current != removed) check(focus == current, "keep surviving selection");
                }
            }
        }
        check(StackedRecentsGeometry.dismissFocus(0, 0, 1) == -1, "dismiss last task");
        System.out.println("PASS: iOS-style deck geometry, projection cache, entry/exit and dismiss focus");
    }
}
'''

with tempfile.TemporaryDirectory(prefix='recents-geometry-', dir='/tmp/opencode') as directory:
    path = Path(directory)
    test = path / 'StackedRecentsGeometryCheck.java'
    test.write_text(harness)
    subprocess.run(['javac', '-d', directory, str(source), str(test)], check=True)
    subprocess.run(['java', '-cp', directory, 'com.smice.flymemod.StackedRecentsGeometryCheck'],
                   check=True)
