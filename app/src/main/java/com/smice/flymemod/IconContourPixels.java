package com.smice.flymemod;

final class IconContourPixels {
    static int[] mask(int[] pixels,int width,int height,float stroke) {
        stroke=Math.max(.5f,stroke);
        float cap=stroke+1f;
        int radius=(int)Math.ceil(cap);
        float[] seeds=new float[pixels.length];
        float[] horizontal=new float[pixels.length];
        for(int y=0;y<height;y++)for(int x=0;x<width;x++) {
            int i=y*width+x;
            float coverage=coverage(pixels[i]);
            // Fractional boundary seeds keep the source's antialiased silhouette.
            // The low-alpha launcher drop shadow is not part of the icon shape.
            float d=coverage<1f ? coverage : cap;
            d=Math.min(d,Math.min(Math.min(x+1,width-x),Math.min(y+1,height-y)));
            seeds[i]=d*d;
        }
        // Separable, bounded squared Euclidean transform. Unlike an eight-neighbour
        // chamfer, diagonals and shallow curves have no preferred grid direction.
        // Only the 2dp contour band matters; cache construction is O(w*h*radius),
        // not an unbounded search, and no work is added to the draw loop.
        for(int y=0;y<height;y++)for(int x=0;x<width;x++) {
            int i=y*width+x;float d=seeds[i];
            for(int dx=-Math.min(radius,x);dx<=Math.min(radius,width-1-x);dx++)
                d=Math.min(d,seeds[i+dx]+dx*dx);
            horizontal[i]=d;
        }
        int[] result=new int[pixels.length];
        for(int y=0;y<height;y++)for(int x=0;x<width;x++) {
            int i=y*width+x;
            int alpha=Math.round(255f*coverage(pixels[i]));
            if(alpha==0)continue;
            float d=horizontal[i];
            for(int dy=-Math.min(radius,y);dy<=Math.min(radius,height-1-y);dy++)
                d=Math.min(d,horizontal[i+dy*width]+dy*dy);
            int red=Math.round(255*Math.min(1,Math.max(0,(float)Math.sqrt(d)-.5f)/stroke));
            result[i]=(alpha<<24)|(red<<16);
        }
        return result;
    }

    private static float coverage(int pixel) {
        return Math.max(0f,((pixel>>>24)-64f)/191f);
    }

}
