# The caller supplies ase_scan {kind width value} for its JTAG transport.
proc ase_wait_ready {} {
    for {set i 0} {$i < 100} {incr i} {
        if {[ase_scan dr 3 0] & 1} { return }
    }
    error "ASE mailbox timed out"
}

proc ase_exchange {value} {
    ase_wait_ready
    return [ase_scan dr 32 $value]
}

proc ase_check {name actual expected} {
    if {$actual != $expected} {
        error [format "%s got 0x%08x, expected 0x%08x" $name $actual $expected]
    }
}

proc ase_wait_running {} {
    ase_scan ir 16 0x2ffd
    for {set i 0} {$i < 100} {incr i} {
        set status [ase_scan dr 32 0]
        if {$status == 1} { return }
    }
    error [format "ASE return timed out, status 0x%08x" $status]
}

proc ase_command {cmd param} {ase_exchange [expr {($cmd << 16) | ($param << 24)}]}

proc ase_read {address size} {
    ase_command 2 $size
    ase_exchange $address
    return [ase_exchange 0]
}

proc ase_write {address size value} {
    ase_command 1 $size
    ase_exchange $address
    return [ase_exchange $value]
}

proc ase_read_reg {index} {
    ase_command 6 $index
    return [ase_exchange 0]
}

proc ase_write_reg {index value} {
    ase_command 5 $index
    ase_exchange $value
}

proc ase_exec {instructions input} {
    ase_command 8 [llength $instructions]
    foreach op $instructions {ase_exchange [expr {$op << 16}]}
    ase_exchange $input
    return [ase_exchange 0]
}

proc ase_test_memory {scratch} {
    # Unused ASE RAM below the reserved monitor stack. Preserve it across this test.
    set next [expr {$scratch + 4}]
    set initial [ase_read $scratch 2]
    set initial_next [ase_read $next 2]
    set failed [catch {
        ase_write $scratch 2 0x11223344
        ase_write [expr {$scratch+1}] 0 0xf1000000
        ase_write [expr {$scratch+2}] 1 0x89ab0000
        ase_check byte [ase_read [expr {$scratch+1}] 0] 0xf1
        ase_check halfword [ase_read [expr {$scratch+2}] 1] 0x89ab
        set expected_word 0x11f189ab
        if {[info exists ::env(J2_ENDIAN)] && $::env(J2_ENDIAN) eq "little"} {
            set expected_word 0x89abf144
        }
        ase_check lanes [ase_read $scratch 2] $expected_word

        ase_command 3 2
        ase_exchange $scratch
        ase_exchange $next
        ase_exchange 0xbad00000
        ase_exchange 0x87654321
        ase_command 4 2
        ase_exchange $scratch
        ase_exchange $next
        set first [ase_exchange 0]
        set last [ase_exchange 0]
        ase_check block_first $first 0xbad00000
        ase_check block_last $last 0x87654321
    } message]
    ase_write $scratch 2 $initial
    ase_write $next 2 $initial_next
    if {$failed} { error $message }
}

proc ase_test_registers {} {
    for {set i 0} {$i < 23} {incr i} {
        set original [ase_read_reg $i]
        set pattern [expr {$i == 8 ? 0xf1 : (0x12100000 + $i * 4)}]
        ase_write_reg $i $pattern
        set actual [ase_read_reg $i]
        ase_write_reg $i $original
        ase_check register_$i $actual $pattern
    }
    # Register edits are staged in the RAM frame until GO.
    set original_pc [ase_read_reg 11]
    set original_sr [ase_read_reg 8]
    set live_pc [ase_read 0xe0000110 2]
    set live_sr [ase_read 0xe0000114 2]
    ase_write_reg 11 [expr {$original_pc ^ 2}]
    ase_write_reg 8 [expr {$original_sr ^ 1}]
    ase_check staged_pc [ase_read_reg 11] [expr {$original_pc ^ 2}]
    ase_check staged_sr [ase_read_reg 8] [expr {$original_sr ^ 1}]
    ase_check hardware_pc [ase_read 0xe0000110 2] $live_pc
    ase_check hardware_sr [ase_read 0xe0000114 2] $live_sr
    ase_write_reg 11 $original_pc
    ase_write_reg 8 $original_sr
    # Exercise SH-2A saved-PC transfers directly, including immediate forwarding
    # between different Rn operands and coherence with the private PPB alias.
    ase_check saved_pc_to_r2 [ase_exec {0x029b 0x2422} 0] $live_pc
    set alternate [expr {$live_pc ^ 2}]
    ase_check r1_to_saved_pc [ase_exec {0x6142 0x018b 0x0e9b 0x24e2} $alternate] $alternate
    ase_check ppb_alias [ase_read 0xe0000110 2] $alternate
    ase_check saved_frame_unchanged [ase_read_reg 11] $original_pc
    ase_check restore_saved_pc [ase_exec {0x6142 0x018b 0x009b 0x2402} $live_pc] $live_pc
    # The injected SR value changes T/Q/M. Save with STC.L on the private stack.
    ase_check ldc_sr [ase_exec {0x6242 0x420e 0x4f03 0x60f6 0x2506} 0x301] 0x301
    ase_check saved_sr_commit [ase_read 0xe0000114 2] 0x301
    ase_check ldc_mem_sr [ase_exec {0x4407 0x4f03 0x60f6 0x2506} $live_sr] $live_sr
    ase_check restored_sr [ase_read 0xe0000114 2] $live_sr
    ase_check invalid_index [ase_read_reg 23] 0xbad00000
    ase_write_reg 255 0x42
    ase_check invalid_write [ase_exchange 0] 0xbad00000
}

proc ase_test_instructions {} {
    ase_command 7 0
    ase_exchange 0x00090000
    ase_exchange 0xcaffee01
    ase_check single_nop [ase_exchange 0] 0xcaffee01
    # mov.l @r4,r0 / add #1,r0 / mov.l r0,@-r5
    ase_check sequence [ase_exec {0x6042 0x7001 0x2506} 0xcaffee01] 0xcaffee02
    ase_check max_sequence [ase_exec [lrepeat 255 0x0009] 0x24012401] 0x24012401
}

proc ase_test_faults {scratch} {
    # The unused PPB address produces a bus error.
    set hole 0xe0080000
    set live_sr [ase_read 0xe0000114 2]
    ase_write 0xe0010044 2 0
    ase_check clear [ase_read 0xe0010044 2] 0
    ase_check bus_error [ase_read $hole 2] 0xbad00000
    ase_check fault_latched [ase_read 0xe0010044 2] 0xbad00000
    ase_command 4 2
    ase_exchange $hole
    ase_exchange [expr {$hole+4}]
    ase_check block_fault1 [ase_exchange 0] 0xbad00000
    ase_check block_fault2 [ase_exchange 0] 0xbad00000
    ase_write $hole 2 0x1234
    ase_check failed_write [ase_exchange 0] 0xbad00000
    ase_check misaligned [ase_read [expr {$scratch+1}] 1] 0xbad00000
    # Read an unmapped address from SDDR, then dereference it.
    ase_check injected_bus_error [ase_exec {0x6042 0x6002} $hole] 0xbad00000
    ase_check rte_preserved_return_sr [ase_read 0xe0000114 2] $live_sr
    ase_check empty_sequence [ase_exec {} 0x12345678] 0x12345678
    ase_command 4 2
    ase_exchange [expr {$scratch + 4}]
    ase_exchange $scratch
    ase_check invalid_range [ase_exchange 0] 0xbad00000
    ase_write 0xe0010044 2 0
    ase_check recovered [ase_exchange 0] 0
    ase_check live_version [ase_exchange 0] 0x54471020
}

proc ase_test_commands {} {
    ase_scan ir 16 0x2ffd
    ase_check halted [ase_scan dr 32 0] 5
    ase_scan ir 16 0x0ffd
    ase_command 0 0
    ase_check version [ase_exchange 0] 0x54471020

    set scratch 0xe0010bf0
    ase_test_memory $scratch
    ase_test_registers
    ase_test_instructions
    ase_test_faults $scratch

    ase_command 9 0
    ase_wait_running
    ase_scan ir 16 0xcffd
    ase_check reentry [ase_exchange 0] 0x42524b0c
    ase_check version_after_break [ase_command 9 0] 0x54471020
    ase_wait_running
    echo "ASE commands 0-9 passed"
}
