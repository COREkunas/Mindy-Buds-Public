#ifndef BCA_CAPTURE_COMPACT_H
#define BCA_CAPTURE_COMPACT_H
#include <stdint.h>
#ifndef BCA_BITS
#error BCA_BITS must be set by the verified profile builder
#endif
#if BCA_BITS != 2 && BCA_BITS != 3
#error Only independently tested 2/3-bit variants are allowed
#endif
#ifndef BCA_CODEC
#error BCA_CODEC must be set
#endif
#define BCA_SAMPLES 2048u
#define BCA_HEADER 48u
#ifndef BCA_PREDICT_QUARTERS
#define BCA_PREDICT_QUARTERS 0
#endif
#define BCA_PACKET (BCA_HEADER + 4u + ((BCA_SAMPLES-1u)*BCA_BITS+7u)/8u)
#ifndef BCA_SLOTS
#define BCA_SLOTS 4u
#endif
/* One instance must have separately reserved RAM, on the SAME MCU as both hooks.
 * No RAM address, allocator or device transport is assumed by this module. */
typedef struct { uint32_t len; uint8_t bytes[BCA_PACKET]; } BcaSlot;
typedef struct {
    uint32_t rate, cursor, sequence, lost, received, read, write, end_sent, errors;
    uint32_t fill;
    int32_t predictor,step_index;
#if BCA_PREDICT_QUARTERS
    int32_t previous;
#endif
    uint32_t input_count,dropping;
    int16_t history[64];
    BcaSlot slots[BCA_SLOTS];
} BcaChannel;
typedef struct {
    uint32_t magic, session, seconds, start_tick, armed;
    BcaChannel channel[2];
} BcaState;
uint32_t bca_state_bytes(void);
int bca_start(BcaState *, uint32_t session, uint32_t seconds, uint32_t clock_us);
void bca_stop(BcaState *);
void bca_fault(BcaState *,uint32_t direction,uint32_t flags);
/* dir 0 = local voice before encoder; dir 1 = remote voice after decoder.
 * Only call at a verified PCM16 mono boundary with CPU-owned input memory.
 * tick is the first sample's timestamp in the same wrapping microsecond clock. */
int bca_capture(BcaState *, uint32_t dir, const int16_t *, uint32_t count,
                uint32_t rate, uint32_t first_sample_tick_us);
uint32_t bca_poll(BcaState *, uint8_t *out, uint32_t capacity);
#endif
