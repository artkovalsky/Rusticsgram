package io.rustics.gram;

import android.graphics.Bitmap;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.Build;
import android.os.SystemClock;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;

/** Sequential VP8/VP9 decoding for the small, bounded reaction cache. */
final class WebmFrames {
    private static final int MAX_SAMPLES=240;

    static Bitmap[] read(File file,WebmAlpha mask,long duration,int count,int side,
                         ReactionFrames.Cancelled cancelled){
        if(cancelled.get())return null;
        long deadline=SystemClock.elapsedRealtime()+1800;
        int[][] pixels=new int[count][side*side];
        try{
            if(!track(file,null,pixels,side,duration*1000,deadline,cancelled))return null;
            if(mask!=null && !track(file,mask,pixels,side,duration*1000,deadline,cancelled))return null;
            Bitmap[] result=new Bitmap[count];
            for(int i=0;i<count;i++){
                if(cancelled.get())return null;
                result[i]=Bitmap.createBitmap(pixels[i],side,side,Bitmap.Config.ARGB_8888);
            }
            return result;
        }catch(IOException | RuntimeException unavailable){
            // Some devices do not expose decoder output as flexible YUV images.
            return null;
        }
    }

    private static boolean track(File file,WebmAlpha mask,int[][] pixels,int side,long durationUs,
                                 long deadline,ReactionFrames.Cancelled cancelled) throws IOException {
        if(cancelled.get() || SystemClock.elapsedRealtime()>=deadline)return false;
        MediaExtractor source=new MediaExtractor();
        MediaCodec decoder=null;
        try{
            if(mask==null)source.setDataSource(file.getAbsolutePath());
            else source.setDataSource(mask);
            if(source.getTrackCount()!=1)return false;
            MediaFormat format=source.getTrackFormat(0);
            String mime=format.getString(MediaFormat.KEY_MIME);
            if(!MediaFormat.MIMETYPE_VIDEO_VP9.equals(mime) && !MediaFormat.MIMETYPE_VIDEO_VP8.equals(mime))return false;
            int width=format.getInteger(MediaFormat.KEY_WIDTH),height=format.getInteger(MediaFormat.KEY_HEIGHT);
            if(width<=0 || height<=0 || width>512 || height>512)return false;
            source.selectTrack(0);
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
            decoder=MediaCodec.createDecoderByType(mime);
            decoder.configure(format,null,null,0);
            decoder.start();
            MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
            boolean inputEnded=false,full=false;
            int samples=0,next=0;
            long first=-1;
            int[] previous=new int[side*side];
            while(!cancelled.get() && SystemClock.elapsedRealtime()<deadline){
                int input=inputEnded?-1:decoder.dequeueInputBuffer(2000);
                if(input>=0){
                    ByteBuffer buffer=decoder.getInputBuffer(input);
                    if(buffer==null)return false;
                    int size=source.readSampleData(buffer,0);
                    if(size<0){
                        decoder.queueInputBuffer(input,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        inputEnded=true;
                    }else{
                        if(++samples>MAX_SAMPLES || source.getSampleTime()<0)return false;
                        decoder.queueInputBuffer(input,0,size,source.getSampleTime(),0);
                        source.advance();
                    }
                }
                int output=decoder.dequeueOutputBuffer(info,3000);
                if(output==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED && Build.VERSION.SDK_INT>=24){
                    MediaFormat out=decoder.getOutputFormat();
                    full=out.containsKey(MediaFormat.KEY_COLOR_RANGE)
                            && out.getInteger(MediaFormat.KEY_COLOR_RANGE)==MediaFormat.COLOR_RANGE_FULL;
                }
                if(output<0)continue;
                try{
                    if(info.size>0){
                        if(first<0)first=info.presentationTimeUs;
                        int until=slot(info.presentationTimeUs-first,durationUs,pixels.length);
                        while(next<until)write(pixels[next++],previous,mask!=null);
                        if(next==pixels.length)return true;
                        try(Image image=decoder.getOutputImage(output)){
                            if(image==null || image.getFormat()!=ImageFormat.YUV_420_888)return false;
                            sample(image,previous,side,full,mask!=null);
                        }
                    }
                    if((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0){
                        if(first<0)return false;
                        while(next<pixels.length)write(pixels[next++],previous,mask!=null);
                        return true;
                    }
                }finally{decoder.releaseOutputBuffer(output,false);}
            }
            return false;
        }finally{
            try{if(decoder!=null)decoder.release();}finally{source.release();}
        }
    }

    // At each output time use the latest decoded sample at or before that time.
    static int slot(long timeUs,long durationUs,int count){
        if(timeUs<=0)return 0;
        if(timeUs>=durationUs)return count;
        return (int)((timeUs*count+durationUs-1)/durationUs);
    }

    static void write(int[] dest,int[] source,boolean mask){
        if(!mask)System.arraycopy(source,0,dest,0,source.length);
        else for(int i=0;i<dest.length;i++)dest[i]=(dest[i]&0xffffff)|(source[i]<<24);
    }

    private static int clamp(int value){return Math.max(0,Math.min(255,value));}

    static int luminance(int y,boolean full){return full?y:clamp(((y-16)*298+128)>>8);}

    private static void sample(Image image,int[] dest,int side,boolean full,boolean mask){
        Rect crop=image.getCropRect();
        Image.Plane[] planes=image.getPlanes();
        ByteBuffer y=planes[0].getBuffer(),u=planes[1].getBuffer(),v=planes[2].getBuffer();
        int ys=planes[0].getRowStride(),us=planes[1].getRowStride(),vs=planes[2].getRowStride();
        int yp=planes[0].getPixelStride(),up=planes[1].getPixelStride(),vp=planes[2].getPixelStride();
        for(int row=0;row<side;row++){
            int j=crop.top+(2*row+1)*crop.height()/(2*side);
            for(int col=0;col<side;col++){
                int i=crop.left+(2*col+1)*crop.width()/(2*side);
                int l=luminance(y.get(y.position()+j*ys+i*yp)&255,full);
                int index=row*side+col;
                if(mask){dest[index]=l;continue;}
                int cb=(u.get(u.position()+(j/2)*us+(i/2)*up)&255)-128;
                int cr=(v.get(v.position()+(j/2)*vs+(i/2)*vp)&255)-128;
                int r=l+(((full?359:409)*cr+128)>>8);
                int g=l-(((full?88:100)*cb+(full?183:208)*cr+128)>>8);
                int b=l+(((full?454:516)*cb+128)>>8);
                dest[index]=0xff000000|(clamp(r)<<16)|(clamp(g)<<8)|clamp(b);
            }
        }
    }
}
