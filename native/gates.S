// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
.syntax unified
.thumb
.arch armv7-a
.section .text.entry,"ax",%progbits

.macro target reg, index
.ifc \reg,r12
    push {r3}
    adr.w r12, gate_table
    ldr r3, [r12, #(\index * 4)]
    add r12,r3
    pop {r3}
.else
    push {r12}
    adr.w r12, gate_table
    ldr \reg, [r12, #(\index * 4)]
    add \reg,r12
    pop {r12}
.endif
.endm

/* Mid-function returns must preserve every register, including scratch registers. */
.macro resume index
    push {r12,lr}
    target r12,\index
    str r12,[sp,#4]
    pop {r12,pc}
.endm

/* A missing or older Utils sees an ordinary writable width/height destination.
 * Its width store signals that nobody handled us. */
#ifdef FAMILY_B
.global family_b
family_b:
.equ DISPLAY_ABI, 0xb1
#else
.equ DISPLAY_ABI, 0xa1
#endif
#ifdef CORE
.macro call_bridge op
    sub sp,#40
    mov r0,sp
    movw r1,#((DISPLAY_ABI << 8) | \op)
    movs r3,#0
    str r3,[sp,#0x1c]
    target r3,2
    blx r3
    ldr r3,[sp,#0x1c]
    add sp,#40
    cmp r3,#0
    it ne
    movne r0,#0
.endm

/* Table: original info, info return, private bridge PLT, log category,
 * setup return, unsupported-stream return, next-stream return,
 * idle predicate return, handled teardown return, stock teardown return,
 * full teardown return. */
.global info_gate
.thumb_func
info_gate:
    push {r4,lr}
    target r12, 0
    blx r12
    mov r4,r0
    cbz r0,1f
    mov r2,r0
    call_bridge 1
1:  mov r0,r4
    pop {r4,lr}
    resume 1

.global setup_gate
.thumb_func
setup_gate:
    push {r0-r5,r12,lr}
    ldr r0,[sp,#(32+0x70)]
    ldr r1,[sp,#(32+0x58)]
    push {r0,r1}
    mov r2,sp
    call_bridge 2
    add sp,#8
    pop {r0-r5,r12,lr}
    target r0,3
    resume 4

.global stream_gate
.thumb_func
stream_gate:
    push {r0-r7,r12,lr}
    sub sp,#16
    str r11,[sp,#0]
    str r7,[sp,#4]
    ldr r0,[sp,#(56+0x58)]
    str r0,[sp,#8]
    str r10,[sp,#12]
    mov r2,sp
    call_bridge 3
    str r0,[sp,#16]
    add sp,#16
    pop {r0-r7,r12,lr}
    cbnz r0,1f
    target r0,3
    resume 5
1:  resume 6

.global idle_gate
.thumb_func
idle_gate:
    add.w r0,r0,#0x16c0
    ldrb r6,[r0,#4]
    cbnz r6,1f
    push {r0-r3,r6,r12,lr}
    sub sp,#4
    str r10,[sp]
    mov r2,sp
    call_bridge 4
    cmp r0,#0
    it ne
    movne r0,#1
    str r0,[sp,#20]
    add sp,#4
    pop {r0-r3,r6,r12,lr}
1:  resume 7

.macro dispatch_teardown preserve_flags=0
    push {r0-r3,r12,lr}
    sub sp,#8
    str r5,[sp]
.if \preserve_flags
    mrs r3,APSR
    str r3,[sp,#4]
.endif
    mov r2,sp
    call_bridge 5
.if \preserve_flags
    ldr r3,[sp,#4]
    msr APSR_nzcvq,r3
.else
    cmp r0,#0
.endif
    add sp,#8
    pop {r0-r3,r12,lr}
.endm

.global teardown_gate
.thumb_func
teardown_gate:
    cmp r12,#111
    bne 1f
    dispatch_teardown
    beq 1f
    resume 8
1:  sub.w lr,r12,#0x64
    resume 9

.global teardown_session_gate
.thumb_func
teardown_session_gate:
    dispatch_teardown 1
    mov r0,r5
    mov r1,r9
    resume 10
#else
/* Table: dlsym PLT, stock StartScreenStream, Start resume,
 * Stop resume, Process resume. */
.global bridge_gate
.thumb_func
bridge_gate:
    cmp r0,#1
    beq 2f
    cmp r0,sp
    bne 1f
    lsrs r3,r1,#8
    cmp r3,#DISPLAY_ABI
    bne 1f
    movs r0,#1
    uxtb r1,r1
    adr.w r12,dispatch_name
    b resolve_bridge
1:  str r1,[r0,#0x1c]
    str r2,[r0,#0x20]
    bx lr
    /* Old Core supplied an invalid destination. Never pass it to stock. */
2:  movs r0,#0
    bx lr

.global start_gate
.thumb_func
start_gate:
    ldr r12,[r0,#8]
    cmp r12,#1
    beq 1f
    push {r3,lr}
    target r12,1
    blx r12
    resume 2
1:  adr.w r12,start_name
    b resolve_video

.global stop_gate
.thumb_func
stop_gate:
    ldr r12,[r0,#8]
    cmp r12,#1
    beq 1f
    push {r4,lr}
    mov r4,r0
    resume 3
1:  adr.w r12,stop_name
    b resolve_video

.global process_gate
.thumb_func
process_gate:
    ldr r12,[r0,#8]
    cmp r12,#1
    beq 1f
    push {r4-r11,lr}
    resume 4
1:  adr.w r12,process_name
    b resolve_video

resolve_bridge:
    push {r0-r7,r12,lr}
    mov r1,r12
    mov.w r0,#-1
    target r3,0
    blx r3
    str r0,[sp,#32]
    pop {r0-r7,r12,lr}
    cmp r12,#0
    it ne
    bxne r12
    movs r0,#0
    bx lr
resolve_video:
    push {r0-r7,r12,lr}
    mov r1,r12
    mov.w r0,#-1
    target r3,0
    blx r3
    str r0,[sp,#32]
    pop {r0-r7,r12,lr}
    cmp r12,#0
    it ne
    bxne r12
    movw r0,#0xe5d4
    movt r0,#0xffff
    bx lr
.balign 4
#ifdef FAMILY_B
/* An A-only HomeRoute library must never handle the second receiver. */
dispatch_name: .asciz "ehr_dispatch_b"
#else
dispatch_name: .asciz "ehr_dispatch"
#endif
start_name: .asciz "ehr_screen_start"
stop_name: .asciz "ehr_screen_stop"
process_name: .asciz "ehr_screen_process"
#endif
.balign 4
.global gate_table
gate_table:
#ifdef CORE
    .rept 11
#else
    .rept 7
#endif
    .word 0
    .endr
.section .note.GNU-stack,"",%progbits
