package com.smice.flymemod;

final class StackedRecentsGeometry {
    private static final float LEFT_FADE_START = 3f;
    private static final float LEFT_CULL_DISTANCE = 4f;
    private static final float LEFT_PEEK = .26f;
    private static final float LEFT_DECAY = .34f;
    private static final float RIGHT_SPACING = .94f;

    private static float leftProgress(float distance) {
        // A deck, not a carousel: each older card exposes a narrower strip.
        return (float) -Math.expm1(-Math.min(0f, distance) * Math.log(LEFT_DECAY));
    }

    static float offset(float distance, float cardWidth, float anchor, float edgeInset) {
        // Leave more of each rear card exposed instead of squeezing the deck.
        // 26% first peek, then 34% of the preceding gap (~39% total spread).
        float stackWidth = Math.min(cardWidth * LEFT_PEEK / (1f - LEFT_DECAY),
                Math.max(0f, anchor - edgeInset));
        // Ease the power-law within the first page to keep a non-zero velocity
        // through focus; beyond it, right-hand cards separate progressively.
        float right = Math.max(0f, distance);
        float slope = cardWidth > 0f
                ? stackWidth * (float)-Math.log(LEFT_DECAY) / (cardWidth * RIGHT_SPACING) : 0f;
        float parallax = right <= 1f
                ? right * (slope + right * (1.8f - 2f * slope + right * (slope - .8f)))
                : (float)Math.pow(right, 1.2f);
        return distance < 0f ? -stackWidth * leftProgress(distance)
                : cardWidth * RIGHT_SPACING * parallax;
    }

    static float scale(float distance) {
        // Flatten the depth slope at focus so the card does not change size
        // abruptly when it passes from the deck to the right-hand reveal.
        float depth = leftProgress(distance);
        return 1f - .08f * depth * depth;
    }

    static float dimAmount(float distance) {
        // Never dim the selected snapshot; brightness only conveys rear depth.
        float depth = leftProgress(distance);
        return .22f * depth * depth;
    }

    static float entryScale(float nativeScale, float startScale, float stackScale,
            float progress, float fullscreenStrength) {
        return nativeScale + nativeScale * (stackScale - 1f) * progress * fullscreenStrength
                + (startScale - nativeScale) * (1f - progress);
    }

    static float entryProgress(float progress, float distance) {
        // A short wave from focus outwards makes the cards visibly unfold.
        // All cards still finish on the shared animation's final frame.
        float delay = Math.min(3f, Math.abs(distance)) * .035f;
        return Math.max(0f, Math.min(1f, (progress - delay) / (1f - delay)));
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
        float progress = Math.max(0f, Math.min(1f, distance + 1f));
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
