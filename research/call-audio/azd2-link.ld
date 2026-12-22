ENTRY(bca_read_hook)
SECTIONS {
 . = 0x100a0088;
 .text : { *(.text*) *(.rodata*) }
 /DISCARD/ : { *(.ARM.exidx*) *(.ARM.extab*) *(.comment*) *(.note*) }
 .data : { *(.data*) }
 .bss : { *(.bss*) *(COMMON) }
 ASSERT(. <= 0x100a11bc, "Capture code exceeds reclaimed audio_test area")
 ASSERT(SIZEOF(.data) == 0, "No initialized RAM without ownership")
 ASSERT(SIZEOF(.bss) == 0, "No unreserved BSS")
}
