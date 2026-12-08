# Simulate the same EDK pcore and wrapper compiled by XST, including the
# Spartan-6 UNISIM power-on shift register.
set board_dir [file dirname [file normalize [info script]]]
source [file join $board_dir reset_ip.tcl]
set unisim [file join $::env(XILINX) vhdl src unisims]
set flags [list --std=93c --ieee=synopsys -fexplicit]
foreach unit {unisim_VCOMP.vhd unisim_VPKG.vhd primitive/SRL16.vhd} {
    exec ghdl -a {*}$flags --work=unisim [file join $unisim $unit] >@stdout 2>@stderr
}
foreach entry [atk_reset_sources $board_dir] {
    lassign $entry library path
    exec ghdl -a {*}$flags --work=$library $path >@stdout 2>@stderr
}
exec ghdl -a {*}$flags [file join $board_dir reset_tb.vhd] >@stdout 2>@stderr
set log [exec ghdl --elab-run {*}$flags atk_reset_tb --assert-level=error --stop-time=50us 2>@1]
puts $log
if {[string first ATK_RESET_PASS $log] < 0} { error "ATK vendor reset simulation did not complete" }
