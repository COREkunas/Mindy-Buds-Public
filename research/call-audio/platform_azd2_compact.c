/* Compact experimental integration, pinned AZD2 only.
 * Profile, memory, duration and STORE_RAM are compile-time constants.
 * STORE_RAM retains up to two seconds without polling until explicit download.
 * It survives transport disconnects, NOT firmware resets or power loss.
 * Readback is restricted to the original peer and session; a new RFCOMM port is allowed.
 * A new START cannot discard undownloaded RAM data in this profile.
 * No flash write/erase/storage API is called. No arbitrary RAM reads/writes
 * exposed over the protocol. R016 reserves START duration 255 for a single call, capped at four hours.
 * Slot 0x20052808 belonged solely to the replaced audio_test result dispatcher.
 * All referenced audio_test handlers are disabled in the candidate image.
 */
#include "capture_compact.h"
#include <stddef.h>
#define FN(addr,type) ((type)(uintptr_t)((addr)|1u))
#define SLOT (*(Context *volatile *)0x20052808u)
#define CTXMAGIC BCA_PROFILE_MAGIC
#define DATA_BYTES 480u
#define WINDOW BCA_WINDOW
typedef struct {
    uint32_t magic,epoch,last_poll,serial,reply_len,pending_len,pending_at,ends;
    uint32_t batch_ack,batch_count;
    uint16_t lengths[WINDOW];
    uint8_t owner[7];
    uint8_t busy;
    BcaState audio;
    uint8_t pending[BCA_PACKET];
    uint8_t reply[WINDOW][16+DATA_BYTES];
} Context;
_Static_assert(sizeof(Context)==BCA_CONTEXT_BYTES,"Compact context contract");
_Static_assert(sizeof(BcaState)==BCA_STATE_BYTES,"Compact audio state contract");
typedef struct {
    uint16_t id,pad;
    uint8_t *payload;
    uint16_t len;
    uint8_t port,reserved[3],peer[6],tail[5];
} Message;
_Static_assert(offsetof(Message,peer)==14,"AZD2 message ABI");
static uint32_t raw_tick(void){return FN(0x1033e3d8,uint32_t(*)(void))();}
/* Stock timer conversion also used by 0x103235d8 and the firmware's epoch /
 * 1000 seconds calculation. Host must check CAPS time advancement before START.
 * Convert a DIFFERENCE so the raw timer wrap does not change the capture clock. */
static uint32_t millis(uint32_t ticks){return FN(0x1033dce8,uint32_t(*)(uint32_t))(ticks);}
static uint32_t enter(void){uint32_t p;__asm volatile("mrs %0, primask\n cpsid i":"=r"(p)::"memory");return p;}
static void leave(uint32_t p){__asm volatile("dmb\n msr primask, %0"::"r"(p):"memory");}
static void copy(uint8_t*d,const uint8_t*s,uint32_t n){while(n--)*d++=*s++;}
void __aeabi_memclr(void*p,uint32_t n){uint8_t*d=p;while(n--)*d++=0;}
void __aeabi_memclr4(void*p,uint32_t n){__aeabi_memclr(p,n);}
static uint32_t get32(const uint8_t*p){return (uint32_t)p[0]|(uint32_t)p[1]<<8|(uint32_t)p[2]<<16|(uint32_t)p[3]<<24;}
static void put32(uint8_t*p,uint32_t n){for(unsigned i=0;i<4;i++)p[i]=(uint8_t)(n>>(8*i));}
static void put16(uint8_t*p,uint32_t n){p[0]=(uint8_t)n;p[1]=(uint8_t)(n>>8);}
static uint32_t free_bytes(void){uint32_t h=*(volatile uint32_t*)0x200cad38u;return h?*(volatile uint32_t*)(uintptr_t)(h+8):0;}
/* Native heap lock, then non-asserting multi_heap_malloc. Leave 12 KiB for the
 * framework. No initializer, audio pool change, or allocation in an audio IRQ.
 * The block is retained until reboot: a preempted hook can never see freed RAM. */
static Context *allocate(void){
    if(FN(0x1031f370,int(*)(void))()<0)return 0;
    Context *c=SLOT;if(c){FN(0x1031f3dc,int(*)(void))();return c->magic==CTXMAGIC?c:0;}
    uint32_t h=*(volatile uint32_t*)0x200cad38u;
    if(h&&free_bytes()>=sizeof(Context)+12288u+32u)
        c=FN(0x1018de50,void*(*)(uint32_t,uint32_t))(h,sizeof(Context));
    if(c){uint8_t*p=(uint8_t*)c;for(unsigned i=0;i<sizeof(*c);i++)p[i]=0;c->magic=CTXMAGIC;__asm volatile("dmb":::"memory");SLOT=c;}
    FN(0x1031f3dc,int(*)(void))();
    return c;
}
static Context *context(void){Context*c=SLOT;return c&&c->magic==CTXMAGIC?c:0;}
static void expire(Context*c){
    uint32_t now=raw_tick();
    if(c->audio.armed&&(millis(now-c->epoch)>=c->audio.seconds*1000u||(!BCA_STORE_RAM&&millis(now-c->last_poll)>1000u)))bca_stop(&c->audio);
}
BcaState *bca_platform_state(void){Context*c=context();if(!c)return 0;expire(c);return c->audio.armed?&c->audio:0;}
uint32_t bca_platform_clock_us(void){Context*c=context();return c?millis(raw_tick()-c->epoch)*1000u:0;}
uint32_t bca_context_bytes(void){return sizeof(Context);}
/* Use the same native response envelope as property_handler_response_zerocopy.
 * The original helper FREES its source buffer immediately after this returns.
 * This adapter keeps its retry cache, so a failed/late response is repeatable. */
static int send_raw(Message*m,uint8_t*p,uint32_t n){
    Message out={0};out.id=0x44;out.port=m->port;out.reserved[1]=255;copy(out.peer,m->peer,6);
    return FN(0x1021a844,int(*)(Message*,uint8_t*,uint16_t))(&out,p,(uint16_t)n);
}
/* Never silently lose an oversized/rejected data reply. Keep the original
 * cache intact; report the native error in a short, separately framed reply. */
static int respond(Message*m,uint8_t*p,uint32_t n){
    int r=send_raw(m,p,n);
    if(r&&n>40){
        uint8_t error[24]={0};copy(error,p,12);error[2]=6;error[3]=2;
        put16(error+12,8);put32(error+16,(uint32_t)r);put32(error+20,n);
        send_raw(m,error,sizeof(error));return r;
    }
    return r;
}
/* Harmless full-size transport check. Flash-resident, no allocation, no
 * capture START, no session mutation, no audio. Same envelope size as POLL. */
static const uint8_t transport_probe[16+DATA_BYTES]={
    [0]=0x35,[1]=0x7f,[3]=2,[12]=0xe0,[13]=1,[16]=0x5a,[495]=0xa5
};
static int owns(Context*c,Message*m,uint32_t session){
    if(!c||c->audio.session!=session||(!BCA_STORE_RAM&&c->owner[0]!=m->port))return 0;
    for(unsigned i=0;i<6;i++)if(c->owner[i+1]!=m->peer[i])return 0;
    return 1;
}
/* READ property 7f30 CAPS, 7f31 START, 7f32 POLL, 7f33 STOP.
 * START body: property[2], session[4], seconds[1], explicit consent marker A5.
 * POLL/STOP body: property[2], session[4], last received reply serial[4].
 * Reply: property[2], status[1], version=2[1], session[4], serial[4],
 *        payload length[2], flags[2], raw BCA byte stream (may split a packet).
 * status 0=OK, 1=bad request, 2=busy, 3=no context/RAM, 4=owner/session, 5=ACK, 6=native send.
 * 7f34 is reserved/unsupported (status 1). R011's optional send counters were
 * removed to keep the new compression logic inside the same reviewed region.
 * Native send rejection still returns its explicit status-6 error packet.
 * Read-only 7f35: eight 496-byte transport probes; no recording or allocation.
 * flags bit0=stopped, bit1=both ENDs serialized, bit2=last reply in batch.
 * One POLL returns up to eight replies. Retry uses the previous batch ACK.
 */
static int streaming_busy(Context*c){
    return c->audio.armed||((c->reply_len||c->pending_len)&&millis(raw_tick()-c->last_poll)<=2000u);
}
int bca_read_hook(Message*m){
    if(!m||!m->payload||m->len<2)return FN(0x10216924,int(*)(Message*))(m);
    uint8_t *p=m->payload;uint32_t prop=p[0]|(uint32_t)p[1]<<8;
    if(prop<0x7f30||prop>0x7f35)return FN(0x10216924,int(*)(Message*))(m);
    uint8_t small[40]={0};put16(small,prop);small[3]=2;
    Context*c=context();uint32_t session=m->len>=6?get32(p+2):0;put32(small+4,session);
#ifdef BCA_PREPARE
    // Explicit PREPARE only. No session creation, START, audio, or owner changes.
    if(prop==0x7f34 && m->len==3 && p[2]==0x50){
        if(!c)c=allocate();
        if(!c)small[2]=3;
        else if(c->busy)small[2]=2;
        else {
            expire(c);
            if(streaming_busy(c))small[2]=2;
        }
        return respond(m,small,16);
    }
#endif
    if(prop==0x7f34||prop==0x7f35){
        if(m->len!=2){small[2]=1;return respond(m,small,16);}
        if(prop==0x7f35){
            int r=0;for(unsigned i=0;i<WINDOW;i++){r=respond(m,(uint8_t*)transport_probe,sizeof(transport_probe));if(r)break;}return r;
        }
        small[2]=1;return send_raw(m,small,16);
    }
    if(prop==0x7f30){
        if(m->len!=2){small[2]=1;return respond(m,small,16);}
        put32(small+16,CTXMAGIC);put32(small+20,millis(raw_tick()));put32(small+24,free_bytes());
        put32(small+28,sizeof(Context));put32(small+32,BCA_MAX_SECONDS);put32(small+36,12288);put16(small+12,24);
        return respond(m,small,40);
    }
    if((prop==0x7f31&&(m->len!=8||!session||p[6]<1||(p[6]>BCA_MAX_SECONDS
#ifdef BCA_CONTINUOUS
       &&p[6]!=255
#endif
       )||p[7]!=0xa5))||
       (prop!=0x7f31&&m->len!=10)){small[2]=1;return respond(m,small,16);}
#ifndef BCA_PREPARE
    if(!c&&prop==0x7f31)c=allocate();
#endif
    if(!c){small[2]=3;return respond(m,small,16);}
    uint32_t mask=enter();if(c->busy){leave(mask);small[2]=2;return respond(m,small,16);}c->busy=1;leave(mask);
    expire(c);
    if(prop==0x7f31){
        /* Never reset an active capture. Keep an unacknowledged reply for a
         * two-second lease; a NEW explicit START can then replace abandoned
         * state without a reboot. Polling alone never discards retry data. */
        if(BCA_STORE_RAM?(c->audio.armed||(c->audio.session&&(c->ends!=3||c->reply_len||c->pending_len))):streaming_busy(c)){small[2]=2;}
        else{
            c->epoch=raw_tick();c->last_poll=c->epoch;c->serial=0;c->ends=0;
            c->reply_len=c->pending_len=c->pending_at=c->batch_count=0;c->batch_ack=0;
            c->owner[0]=m->port;copy(c->owner+1,m->peer,6);
            uint32_t seconds=p[6];
#ifdef BCA_CONTINUOUS
            if(seconds==255)seconds=14400;
#endif
            if(!bca_start(&c->audio,session,seconds,0))small[2]=2;
        }
    }else if(!owns(c,m,session)){small[2]=4;}
    else{
        uint32_t ack=get32(p+6);c->last_poll=raw_tick();
        if(prop==0x7f33)bca_stop(&c->audio);
        if(ack==c->serial){c->batch_count=c->reply_len=0;}
        else if(!c->batch_count||ack!=c->batch_ack){small[2]=5;goto done;}
        if(!c->batch_count){
            c->batch_ack=ack;
            for(unsigned k=0;k<WINDOW;k++){
                uint8_t*r=c->reply[k];uint32_t n=0;
                while(n<DATA_BYTES){
                    if(c->pending_at==c->pending_len){
                        c->pending_at=0;c->pending_len=bca_poll(&c->audio,c->pending,BCA_PACKET);
                        if(!c->pending_len)break;
                        if(c->pending[5]==2)c->ends|=1u<<c->pending[6];
                    }
                    uint32_t take=c->pending_len-c->pending_at;if(take>DATA_BYTES-n)take=DATA_BYTES-n;
                    copy(r+16+n,c->pending+c->pending_at,take);n+=take;c->pending_at+=take;
                }
                if(c->pending_at==c->pending_len)c->pending_len=c->pending_at=0;
                if(!n)break;
                c->serial++;put32(r+4,session);put32(r+8,c->serial);put16(r+12,n);r[2]=0;r[3]=2;
                put16(r+14,(!c->audio.armed?1u:0u)|((c->ends==3&&!c->pending_len)?2u:0u));
                c->lengths[k]=(uint16_t)(n+16);c->batch_count++;c->reply_len+=n+16;
            }
            if(c->batch_count)c->reply[c->batch_count-1][14]|=4;
        }
        if(c->batch_count){
            int result=0;
            for(unsigned k=0;k<c->batch_count;k++){
                uint8_t*r=c->reply[k];put16(r,prop);result=respond(m,r,c->lengths[k]);
                if(result)break;
            }
            c->busy=0;return result;
        }
        put32(small+8,c->serial);put16(small+14,(!c->audio.armed?1u:0u)|(c->ends==3?2u:0u)|4u);
    }
done:
    {int r=respond(m,small,16);c->busy=0;return r;}
}
const char *bca_disabled_test(void){
#if BCA_PREDICT_QUARTERS
    return "disabled";
#else
    return "audio tests disabled";
#endif
}
