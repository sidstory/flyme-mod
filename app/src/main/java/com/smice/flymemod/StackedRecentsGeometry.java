package com.smice.flymemod;

final class StackedRecentsGeometry {
    private static final float LEFT_FADE_START = 3f;
    private static final float LEFT_CULL_DISTANCE = 4f;
    private static final float PAGE_SPACING = .72f;

    private static float leftProgress(float distance) {
        // A deck, not a carousel: each older card exposes a narrower strip.
        return (float) -Math.expm1(Math.min(0f, distance) * .8f);
    }

    static float offset(float distance, float cardWidth, float anchor, float edgeInset) {
        float spacing = cardWidth * PAGE_SPACING;
        // Keep the back of the deck on screen, including on narrow displays.
        float stackWidth = Math.min(spacing, Math.max(0f, anchor - edgeInset));
        return distance < 0f ? -stackWidth * leftProgress(distance) : spacing * distance;
    }

    static float scale(float distance) {
        // Rear cards recede; right cards are only slightly larger, with a bounded
        // continuous transition back to the focused card's native size.
        return distance <= 0f ? 1f - .06f * leftProgress(distance)
                : 1f + .015f * (float) -Math.expm1(-distance * 1.5f);
    }

    static float dimAmount(float distance) {
        // The focused card sits behind the slightly larger right card. Keep a
        // small brightness step between them, fading it smoothly during paging.
        float progress = Math.max(0f, Math.min(1f, distance));
        float focusDim = .04f * (1f - progress * progress * (3f - 2f * progress));
        return focusDim + .24f * leftProgress(distance);
    }

    static float entryScale(float nativeScale, float startScale, float stackScale,
            float progress, float fullscreenStrength) {
        return nativeScale + nativeScale * (stackScale - 1f) * progress * fullscreenStrength
                + (startScale - nativeScale) * (1f - progress);
    }

    static float translationForCenter(float center, float origin, float scroll,
            float size, float pivot, float scale) {
        return center - (origin - scroll + pivot + (size * .5f - pivot) * scale);
    }

    static float alpha(float distance) {
        return 1f;
    }

    static float leftEdgeVisibility(float distance) {
        // Only retire cards behind the visible deck; nearby snapshots stay opaque.
        float progress = Math.max(0f, Math.min(1f,
                (distance + LEFT_CULL_DISTANCE) / (LEFT_CULL_DISTANCE - LEFT_FADE_START)));
        return progress * progress * (3f - 2f * progress);
    }

    static float blurDp(float distance) {
        // Depth comes from overlap, edge shadows and brightness, not blur.
        return 0f;
    }

    static float titleVisibility(float distance) {
        float progress = Math.max(0f, Math.min(1f, distance + 1.5f));
        return progress * progress * (3f - 2f * progress);
    }

    static int previousPage(int running, int next, int count) {
        // Preserve an explicit horizontal selection. The next MRU item is index + 1.
        return running >= 0 && next == running && running + 1 < count ? running + 1 : -1;
    }

    static int dismissFocus(int current, int removed, int count) {
        if (count <= 1 || removed < 0 || removed >= count) return -1;
        current = Math.max(0, Math.min(current, count - 1));
        return current != removed ? current : removed == count - 1 ? removed - 1 : removed + 1;
    }

    static final class Projection {
        private boolean valid;
        private float distance, size, anchor, inset;
        float scale, offset, opacity, title, blur;

        boolean update(float distance, float size, float anchor, float inset) {
            if (valid && this.distance == distance && this.size == size
                    && this.anchor == anchor && this.inset == inset) return false;
            this.distance = distance;
            this.size = size;
            this.anchor = anchor;
            this.inset = inset;
            scale = scale(distance);
            offset = offset(distance, size, anchor, inset);
            opacity = alpha(distance) * leftEdgeVisibility(distance);
            blur = blurDp(distance);
            title = titleVisibility(distance);
            valid = true;
            return true;
        }
    }

    private StackedRecentsGeometry() {}
}
