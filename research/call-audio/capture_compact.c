#include "capture_compact.h"
#define MAGIC 0x31414342u
static uint32_t enter(void) { uint32_t p; __asm volatile("mrs %0, primask\n cpsid i":"=r"(p)::"memory"); return p; }
static void leave(uint32_t p) { __asm volatile("dmb\n msr primask, %0"::"r"(p):"memory"); }
static void u16(uint8_t *p,uint32_t v){p[0]=(uint8_t)v;p[1]=(uint8_t)(v>>8);}
static void u32(uint8_t *p,uint32_t v){u16(p,v);u16(p+2,v>>16);}
static uint32_t crc(const uint8_t *p,uint32_t n){
    uint32_t c=~0u;
    while(n--){c^=*p++;for(unsigned k=0;k<8;k++)c=(c>>1)^(0xedb88320u&(0u-(c&1u)));}
    return ~c;
}
static void copy(uint8_t *d,const uint8_t *s,uint32_t n){while(n--)*d++=*s++;}
static void header(BcaState *s,uint8_t *out,uint32_t dir,uint32_t kind,uint32_t first,
                   uint32_t count,uint32_t tick){
    BcaChannel *c=&s->channel[dir];
    u32(out,MAGIC);out[4]=1;out[5]=(uint8_t)kind;out[6]=(uint8_t)dir;out[7]=BCA_CODEC;
    u32(out+8,s->session);u32(out+12,c->sequence++);u32(out+16,first);u32(out+20,8000);
    u16(out+24,count);u16(out+26,count?4u+((count-1u)*BCA_BITS+7u)/8u:0u);u32(out+28,c->lost);u32(out+32,tick);
    u32(out+36,c->errors);u32(out+40,0);u32(out+44,0);
}
/* CRC work belongs to the transport task, after the bounded copy releases PRIMASK. */
static uint32_t seal(uint8_t *out,uint32_t n){u32(out+40,crc(out+BCA_HEADER,n-BCA_HEADER));u32(out+44,crc(out,44));return n;}
uint32_t bca_state_bytes(void){return sizeof(BcaState);}
int bca_start(BcaState *s,uint32_t session,uint32_t seconds,uint32_t tick){
    if(!s||!session||!seconds||seconds>14400)return 0;
    uint32_t p=enter();
    /* Adapter must allocate and zero this instance before its first use. */
    if(s->magic==MAGIC&&s->armed){leave(p);return 0;}
    s->magic=0;s->armed=0;leave(p);
    /* The transport serializes START. Inactive hooks reject magic==0; clear the
     * queues without holding interrupts off for the whole state allocation. */
    uint8_t *b=(uint8_t *)s;for(unsigned i=0;i<sizeof(*s);i++)b[i]=0;
    p=enter();
    s->magic=MAGIC;s->session=session;s->seconds=seconds;s->start_tick=tick;s->armed=1;
    leave(p);return 1;
}
/* Experimental BCA codec 4 = 3-bit differential, adaptation {-1,-1,2,4};
 * codec 5 = 2-bit differential, adaptation {-1,2}. Both retain 8 kHz.
 * Codec 6 uses the same 3-bit quantizer with forecast = last + (last-previous)/2
 * (arithmetic shift), clamped before quantization. Both histories reset to the
 * first sample of each independent block; state is not shared across blocks.
 * Independent blocks start with PCM16LE predictor, step index, zero reserved.
 * Codes are packed least-significant bit first; unused high bits remain zero.
 * No WAV/SWF/RTP bitstream compatibility is claimed. */
static const int16_t step_table[89]={
7,8,9,10,11,12,13,14,16,17,19,21,23,25,28,31,34,37,41,45,50,55,60,66,
73,80,88,97,107,118,130,143,157,173,190,209,230,253,279,307,337,371,
408,449,494,544,598,658,724,796,876,963,1060,1166,1282,1411,1552,
1707,1878,2066,2272,2499,2749,3024,3327,3660,4026,4428,4871,5358,
5894,6484,7132,7845,8630,9493,10442,11487,12635,13899,15289,16818,
18500,20350,22385,24623,27086,29794,32767};
#if BCA_BITS == 3
static const int8_t index_delta[4]={-1,-1,2,4};
#else
static const int8_t index_delta[2]={-1,2};
#endif
static unsigned encode(BcaChannel*c,int sample){
    int forecast=c->predictor;
#if BCA_PREDICT_QUARTERS
    forecast+=((c->predictor-c->previous)*(int)BCA_PREDICT_QUARTERS)>>2;
    if(forecast>32767)forecast=32767;if(forecast< -32768)forecast=-32768;
    c->previous=c->predictor;
#endif
    int diff=sample-forecast,step=step_table[c->step_index],delta=step>>(BCA_BITS-1);
    unsigned code=0;if(diff<0){code=1u<<(BCA_BITS-1);diff=-diff;}
    for(unsigned bit=1u<<(BCA_BITS-2);bit;bit>>=1){if(diff>=step){code|=bit;diff-=step;delta+=step;}step>>=1;}
    int pred=forecast+((code&(1u<<(BCA_BITS-1)))?-delta:delta);
    if(pred>32767)pred=32767;if(pred< -32768)pred=-32768;c->predictor=pred;
    int index=c->step_index+index_delta[code&((1u<<(BCA_BITS-1))-1)];if(index<0)index=0;if(index>88)index=88;c->step_index=index;
    return code;
}
#if BCA_SLOTS==5
static __attribute__((noinline)) BcaSlot *slot_at(BcaChannel *c,uint32_t index){
    return &c->slots[index%BCA_SLOTS];
}
#else
#define slot_at(c,index) (&(c)->slots[(index)%BCA_SLOTS])
#endif
static void finish(BcaChannel*c){
    if(!c->fill)return;
    BcaSlot*slot=slot_at(c,c->write);uint32_t bytes=4+((c->fill-1)*BCA_BITS+7)/8;
    u16(slot->bytes+24,c->fill);u16(slot->bytes+26,bytes);slot->len=BCA_HEADER+bytes;
    c->write++;c->fill=0;
}
void bca_stop(BcaState*s){uint32_t p=enter();if(s&&s->magic==MAGIC){s->armed=0;for(unsigned d=0;d<2;d++)finish(&s->channel[d]);}leave(p);}
void bca_fault(BcaState*s,uint32_t d,uint32_t flags){uint32_t p=enter();if(s&&s->magic==MAGIC&&d<2){s->channel[d].errors|=flags;bca_stop(s);}leave(p);}
/* Linear-phase Q15 anti-alias FIR, 16 -> 8 kHz. Symmetric 63 taps.
 * Coefficients sum to 32768; worst full-scale signed accumulator fits int32.
 * The history survives callback boundaries and uses input parity, not lengths.
 * Rate 8 kHz is already narrowband and bypasses this decimator. */
static const int16_t fir[32]={-14,20,27,-12,-45,-9,63,49,-66,-109,34,176,49,-219,-187,198,362,-71,-524,-188,600,577,-497,-1062,104,1575,752,-2030,-2587,2344,10114,13920};
static int filtered(BcaChannel*c){
    uint32_t n=c->input_count;
    int32_t acc=fir[31]*c->history[(n-32)&63];
    for(unsigned j=0;j<31;j++)
        acc+=fir[j]*(c->history[(n-1-j)&63]+c->history[(n-63+j)&63]);
    int sample=acc>>15;
    if(sample>32767)sample=32767;if(sample< -32768)sample=-32768;
    return sample;
}
int bca_capture(BcaState*s,uint32_t dir,const int16_t*pcm,uint32_t count,uint32_t rate,uint32_t tick){
    if(!s||dir>1||!pcm||!count||count>1440)return 0;
    if(rate!=8000&&rate!=16000)return 0;
    uint32_t p=enter();if(s->magic!=MAGIC||!s->armed){leave(p);return 0;}
    BcaChannel*c=&s->channel[dir];
    if(c->rate&&c->rate!=rate){bca_fault(s,dir,1);leave(p);return 0;}
#ifndef BCA_CONTINUOUS
    if(tick-s->start_tick>300000000u){bca_fault(s,dir,2);leave(p);return 0;}
#endif
    c->rate=rate;uint32_t limit=8000*s->seconds,done=0,session=s->session;
    leave(p);
    while(done<count&&c->cursor<limit){
        p=enter();
        if(!s->armed||s->session!=session){leave(p);break;}
        unsigned chunk=0;
        while(done<count&&c->cursor<limit&&chunk++<8){
            int sample=pcm[done++];
            c->history[c->input_count++&63]=(int16_t)sample;
            if(rate==16000){if(c->input_count&1)continue;sample=filtered(c);}
            if(c->write-c->read>=BCA_SLOTS){
                c->lost++;c->cursor++;
                if(!c->dropping)c->sequence++;
                c->dropping=1;continue;
            }
            c->dropping=0;
            BcaSlot*slot=slot_at(c,c->write);uint8_t*b=slot->bytes+BCA_HEADER;
            if(!c->fill){
                header(s,slot->bytes,dir,1,c->cursor,0,tick-s->start_tick+(done-1)*1000000u/rate);
                u16(b,(uint16_t)sample);b[2]=(uint8_t)c->step_index;b[3]=0;c->predictor=sample;
#if BCA_PREDICT_QUARTERS
                c->previous=sample;
#endif
            }else{
                unsigned code=encode(c,sample),pos=(c->fill-1)*BCA_BITS,at=4+(pos>>3),shift=pos&7;
                if(!shift)b[at]=(uint8_t)code;else b[at]|=(uint8_t)(code<<shift);
                if(shift>8-BCA_BITS)b[at+1]=(uint8_t)(code>>(8-shift));
            }
            c->fill++;c->cursor++;c->received++;
            if(c->fill==BCA_SAMPLES||c->cursor==limit)finish(c);
        }
        leave(p);
    }
    return (int)done;
}
uint32_t bca_poll(BcaState *s,uint8_t *out,uint32_t capacity){
    if(!s||!out||capacity<BCA_PACKET)return 0;
    uint32_t p=enter();if(s->magic!=MAGIC){leave(p);return 0;}
    /* Fair alternation using total consumed packet parity; each direction FIFO. */
    uint32_t first=(s->channel[0].read+s->channel[1].read)&1u;
    for(unsigned i=0;i<2;i++){
        uint32_t d=(first+i)&1u;BcaChannel *c=&s->channel[d];
        if(c->read<c->write){BcaSlot *slot=slot_at(c,c->read);uint32_t n=slot->len;
            if(n<BCA_HEADER||n>BCA_PACKET){s->armed=0;c->errors|=4;leave(p);return 0;}
            copy(out,slot->bytes,n);c->read++;leave(p);return seal(out,n);}
    }
    if(!s->armed)for(unsigned d=0;d<2;d++){
        BcaChannel *c=&s->channel[d];if(!c->end_sent){header(s,out,d,2,c->cursor,0,0);c->end_sent=1;leave(p);return seal(out,BCA_HEADER);}
    }
    leave(p);return 0;
}
