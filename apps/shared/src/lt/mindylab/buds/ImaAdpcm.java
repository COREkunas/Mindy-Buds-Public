package lt.mindylab.buds;

import java.io.IOException;

/** BCA codecs 2/3: IMA4; codecs 4/5: generalized 3/2-bit differential blocks.
 * LE first sample/index/zero header, codes packed least-significant bit first.
 * Compact 3-bit adaptation is {-1,-1,2,4}; 2-bit is {-1,2}.
 * Codec 6 uses 3 bits and a fixed half-slope predictor, reset per block.
 * Each block is independently decodable; all unused final bits must be zero.
 * This is BCA framing, not RTP DVI4 or a WAVE container. */
public final class ImaAdpcm {
    private ImaAdpcm() {}
    private static final int[] STEP={7,8,9,10,11,12,13,14,16,17,19,21,23,25,28,31,34,37,41,45,50,55,60,66,73,80,88,97,107,118,130,143,157,173,190,209,230,253,279,307,337,371,408,449,494,544,598,658,724,796,876,963,1060,1166,1282,1411,1552,1707,1878,2066,2272,2499,2749,3024,3327,3660,4026,4428,4871,5358,5894,6484,7132,7845,8630,9493,10442,11487,12635,13899,15289,16818,18500,20350,22385,24623,27086,29794,32767};
    private static final int[] INDEX={-1,-1,-1,-1,2,4,6,8};
    public static byte[] decode(byte[] block,int length,int count)throws IOException{
        return decode(block,length,count,4,1024,0);
    }
    public static byte[] decodeCompact(byte[] block,int length,int count,int bits)throws IOException{
        Checks.require(bits==2||bits==3,AppText.t("Invalid compact ADPCM encoding.","Netinkamas kompaktiško ADPCM kodavimas."));
        return decode(block,length,count,bits,2048,0);
    }
    public static byte[] decodePredictive3(byte[] block,int length,int count)throws IOException{
        return decode(block,length,count,3,2048,2);
    }
    private static byte[] decode(byte[] block,int length,int count,int bits,int maximum,int slopeQuarters)throws IOException{
        Checks.require(block!=null&&count>=1&&count<=maximum&&length==4+((count-1)*bits+7)/8&&length<=block.length,"Netinkamas ADPCM bloko dydis.");
        int predictor=(short)((block[0]&255)|(block[1]&255)<<8),index=block[2]&255;
        Checks.require(index<=88&&block[3]==0,AppText.t("Invalid ADPCM state.","Netinkama ADPCM būsena."));
        int used=((count-1)*bits)&7;
        if(used!=0)Checks.require(((block[length-1]&255)>>>used)==0,AppText.t("Invalid ADPCM padding.","Netinkamas ADPCM užpildas."));
        byte[] pcm=new byte[count*2];pcm[0]=block[0];pcm[1]=block[1];
        int[] adaptation=bits==4?INDEX:bits==3?new int[]{-1,-1,2,4}:new int[]{-1,2};
        int sign=1<<(bits-1),magnitudeMask=sign-1,previous=predictor;
        for(int i=1;i<count;i++){
            int at=(i-1)*bits,offset=4+at/8,word=block[offset]&255;
            if(offset+1<length)word|=(block[offset+1]&255)<<8;
            int n=(word>>>(at&7))&((1<<bits)-1),step=STEP[index],diff=step>>(bits-1);
            for(int b=0;b<bits-1;b++)if((n&(1<<b))!=0)diff+=step>>(bits-2-b);
            int forecast=Math.max(-32768,Math.min(32767,predictor+((predictor-previous)*slopeQuarters>>2)));
            previous=predictor;predictor=Math.max(-32768,Math.min(32767,forecast+((n&sign)!=0?-diff:diff)));
            index=Math.max(0,Math.min(88,index+adaptation[n&magnitudeMask]));
            pcm[i*2]=(byte)predictor;pcm[i*2+1]=(byte)(predictor>>8);
        }
        return pcm;
    }
}
