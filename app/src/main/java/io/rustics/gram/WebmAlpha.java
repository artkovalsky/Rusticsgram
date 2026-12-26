package io.rustics.gram;

import android.media.MediaDataSource;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.Arrays;

/**
 * WebM stores the VP9 mask in BlockAdditional, which Android's Matroska
 * extractor doesn't pass to the video decoder. Give the same decoder a
 * second, in-memory view with mask packets in place of colour packets.
 * Only single-track, unlaced emoji are supported. A declared but incomplete
 * mask must fall back to a thumbnail, never to the opaque colour plane.
 */
final class WebmAlpha extends MediaDataSource {
    private static final int SEGMENT=0x18538067, TRACKS=0x1654ae6b, ENTRY=0xae,
            VIDEO=0xe0, ALPHA_MODE=0x53c0, CLUSTER=0x1f43b675,
            SIMPLE_BLOCK=0xa3, GROUP=0xa0, BLOCK=0xa1, ADDITIONS=0x75a1,
            MORE=0xa6, ADD_ID=0xee, ADDITIONAL=0xa5, VOID=0xec;
    private final byte[] data;

    private WebmAlpha(byte[] data){this.data=data;}
    @Override public long getSize(){return data.length;}
    @Override public int readAt(long position,byte[] buffer,int offset,int size){
        if(size==0)return 0;
        if(position<0 || position>=data.length)return -1;
        int n=Math.min(size,data.length-(int)position);
        System.arraycopy(data,(int)position,buffer,offset,n);
        return n;
    }
    @Override public void close(){}

    static WebmAlpha open(File file) throws IOException {
        long size=file.length();
        if(size<=0 || size>131072)throw invalid();
        byte[] source=new byte[(int)size];
        try(DataInputStream input=new DataInputStream(new FileInputStream(file))){
            input.readFully(source);
        }
        Element segment=new Element(source).child(SEGMENT);
        if(segment==null)throw invalid();
        Element tracks=segment.child(TRACKS);
        if(tracks==null)throw invalid();
        int entries=0;
        Element alpha=null;
        for(int p=tracks.body;p<tracks.end;){
            Element track=new Element(source,p,tracks.end);
            p=track.end;
            if(track.id!=ENTRY)continue;
            entries++;
            Element video=track.child(VIDEO);
            Element mode=video==null?null:video.child(ALPHA_MODE);
            if(mode!=null && mode.number()!=0)alpha=mode;
        }
        if(alpha==null)return null;
        if(entries!=1 || alpha.number()!=1)throw invalid();
        byte[] mask=source.clone();
        Arrays.fill(mask,alpha.body,alpha.end,(byte)0);
        int blocks=0;
        for(int p=segment.body;p<segment.end;){
            Element cluster=new Element(source,p,segment.end);
            p=cluster.end;
            if(cluster.id!=CLUSTER)continue;
            for(int q=cluster.body;q<cluster.end;){
                Element group=new Element(source,q,cluster.end);
                q=group.end;
                if(group.id==SIMPLE_BLOCK)throw invalid();
                if(group.id==GROUP){
                    replaceBlock(group,mask);
                    blocks++;
                }
            }
        }
        if(blocks==0)throw invalid();
        return new WebmAlpha(mask);
    }

    private static void replaceBlock(Element group,byte[] mask) throws IOException {
        Element block=group.child(BLOCK),additions=group.child(ADDITIONS);
        if(block==null || additions==null)throw invalid();
        Element more=additions.child(MORE);
        if(more==null)throw invalid();
        Element id=more.child(ADD_ID),alpha=more.child(ADDITIONAL);
        if((id!=null && id.number()!=1) || alpha==null || alpha.body==alpha.end)throw invalid();

        // Keep the track number, signed timecode and flags, with one frame per block.
        byte[] src=group.src;
        int header=width(src,block.body,block.end,8)+3;
        if(block.body+header>=block.end || (src[block.body+header-1]&6)!=0)throw invalid();
        int payload=alpha.end-alpha.body;
        int out=group.body;
        for(int p=group.body;p<group.end;){
            Element part=new Element(src,p,group.end);
            if(part.id==BLOCK){
                if(part.body!=block.body || out+4+header+payload>group.end)throw invalid();
                out=writeHeader(mask,out,BLOCK,header+payload);
                System.arraycopy(src,block.body,mask,out,header);
                System.arraycopy(src,alpha.body,mask,out+header,payload);
                out+=header+payload;
            }else if(part.id!=ADDITIONS){
                if(part.end-p>group.end-out)throw invalid();
                System.arraycopy(src,p,mask,out,part.end-p);
                out+=part.end-p;
            }
            p=part.end;
        }
        // Padding keeps every cluster, cue and seek offset unchanged.
        if(group.end-out<4)throw invalid();
        out=writeHeader(mask,out,VOID,group.end-out-4);
        Arrays.fill(mask,out,group.end,(byte)0);
    }

    // Three-byte EBML sizes cover the entire 128 KiB input budget.
    private static int writeHeader(byte[] dest,int p,int id,int size){
        dest[p]=(byte)id;
        dest[p+1]=(byte)(0x20|(size>>>16));
        dest[p+2]=(byte)(size>>>8);
        dest[p+3]=(byte)size;
        return p+4;
    }

    private static IOException invalid(){return new IOException("Unsupported WebM mask");}

    private static int width(byte[] src,int p,int end,int max) throws IOException {
        if(p>=end)throw invalid();
        int n=Integer.numberOfLeadingZeros(src[p]&255)-23;
        if(n>max || n>end-p)throw invalid();
        return n;
    }

    /** Bounded EBML reader. Only the known containers above are traversed. */
    private static final class Element {
        final byte[] src;
        final int id,body,end;
        Element(byte[] src){this.src=src;id=0;body=0;end=src.length;}
        Element(byte[] src,int p,int limit) throws IOException {
            this.src=src;
            int n=width(src,p,limit,4);
            int tag=0;
            for(int i=0;i<n;i++)tag=(tag<<8)|(src[p++]&255);
            id=tag;
            n=width(src,p,limit,8);
            long length=src[p++]&(255>>n);
            for(int i=1;i<n;i++)length=(length<<8)|(src[p++]&255);
            if(id==SEGMENT && length==(1L<<(7*n))-1)length=limit-p;
            if(length>limit-p)throw invalid();
            body=p;
            end=p+(int)length;
        }
        Element child(int wanted) throws IOException {
            for(int p=body;p<end;){
                Element item=new Element(src,p,end);
                if(item.id==wanted)return item;
                p=item.end;
            }
            return null;
        }
        long number() throws IOException {
            if(end-body>8)throw invalid();
            long value=0;
            for(int p=body;p<end;p++)value=(value<<8)|(src[p]&255);
            return value;
        }
    }
}
