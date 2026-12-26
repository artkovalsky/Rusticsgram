package io.rustics.gram;

import org.junit.Test;
import static org.junit.Assert.*;

public class WebmFramesTest {
    @Test public void twoWebmFramesSplitTheHalfSecondStripAt250Milliseconds(){
        assertEquals(0,WebmFrames.slot(0,500000,6));
        assertEquals(3,WebmFrames.slot(250000,500000,6));
        assertEquals(4,WebmFrames.slot(250001,500000,6));
        assertEquals(6,WebmFrames.slot(Long.MAX_VALUE,500000,6));
    }

    @Test public void opacityChangesKeepTheColourPlaneIntact(){
        int[] rgb={0xffaabbcc,0xff556677,0xff113355};
        int[] dest=new int[3];
        WebmFrames.write(dest,rgb,false);
        WebmFrames.write(dest,new int[]{255,128,0},true);
        assertArrayEquals(new int[]{0xffaabbcc,0x80556677,0x00113355},dest);
        assertEquals(0xff556677,rgb[1]);
    }

    @Test public void alphaRespectsBothVideoAndFullLumaRanges(){
        assertEquals(0,WebmFrames.luminance(16,false));
        assertEquals(255,WebmFrames.luminance(235,false));
        assertEquals(0,WebmFrames.luminance(0,false));
        assertEquals(255,WebmFrames.luminance(255,false));
        assertEquals(16,WebmFrames.luminance(16,true));
        assertEquals(235,WebmFrames.luminance(235,true));
    }
}
