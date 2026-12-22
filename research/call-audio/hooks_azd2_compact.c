/* ABI adapters for the pinned SM-R640 AZD2 image only.
 * test-link.ld binds emulator stubs; azd2-link.ld links the R011 platform.
 */
#include "capture_compact.h"
extern BcaState *bca_platform_state(void);
extern uint32_t bca_platform_clock_us(void);
static uint32_t word(uint32_t address){return *(volatile const uint32_t *)(uintptr_t)address;}
static int ready(void){return *(volatile const uint8_t *)0x2005549cu && word(0x200554b0u);}

/* Replace BL at 0x100a5150. Preserve the original fifth stack argument and return.
 * 0x1008db8c processes src=r1, dst=r2, bytes=r3; its handle+0x28 is sample bits
 * and handle+0x34 is channel count. Capture destination AFTER the ramp.
 */
int bca_tx_ramp_hook(uint32_t handle,const int16_t *source,int16_t *destination,
                     uint32_t bytes,uint32_t interleaved){
    typedef int (*Ramp)(uint32_t,const int16_t *,int16_t *,uint32_t,uint32_t);
    int result=((Ramp)(uintptr_t)0x1008db8du)(handle,source,destination,bytes,interleaved);
    BcaState *s=bca_platform_state();uint32_t tick=s?bca_platform_clock_us():0;
    if(s&&result==0&&handle>=1&&handle<=20&&destination&&!(bytes&1)&&bytes<=2880&&ready()){
        uint32_t config=0x20037a80u+(handle-1)*0x74u;
        uint32_t rate=word(0x200554a0u);
        if(bytes&&word(config+0x28)==16&&word(config+0x34)==1&&(rate==8000||rate==16000))
            bca_capture(s,0,destination,bytes/2,rate,tick);
        else bca_fault(s,0,8);
    }else if(s)bca_fault(s,0,8);
    return result;
}

/* Replace BL at 0x100a4f3a, NOT the following speech_rx_process BL.
 * 0x1008e2f0 expands signed PCM16 into 24-in-32 via <<8, backwards for aliasing.
 * Source MUST be copied BEFORE expansion. The following speech stage uses 32-bit
 * containers. Rate here is the VQE RX rate at 0x200554b4, not the SCO rate.
 * This covers the non-null codec branch; LE/codec-null path remains unsupported.
 */
void bca_rx_expand_hook(const int16_t *source,int32_t *destination,uint32_t count){
    typedef void (*Expand)(const int16_t *,int32_t *,uint32_t);
    BcaState *s=bca_platform_state();
    if(s){uint32_t rate=word(0x200554b4u);
        if(source&&count&&count<=1440&&ready()&&(rate==8000||rate==16000))
            bca_capture(s,1,source,count,rate,bca_platform_clock_us());
        else bca_fault(s,1,8);
    }
    ((Expand)(uintptr_t)0x1008e2f1u)(source,destination,count);
}
