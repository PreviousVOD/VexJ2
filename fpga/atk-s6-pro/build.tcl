set generator j2.Generate_AtkS6Pro
set top j2_atk_s6_pro
set board_part xc6slx16-2-ftg256
set ucf_file pins.ucf

source [file join [file dirname [info script]] reset_ip.tcl]

proc board_prepare {} {
    global board_dir work top source_files vhdl_sources
    set vhdl_sources [atk_reset_sources $board_dir]
    set ip [file join $work mig]
    file mkdir $ip
    file copy -force [file join $board_dir mig.prj] [file join $board_dir ddr3.xco] $ip
    cd $ip
    set xco [open ddr3.xco r]
    set cgp [open coregen.cgp w]
    foreach line [split [read $xco] \n] {
        if {[string match {SET *} $line]} { puts $cgp $line }
    }
    close $xco
    close $cgp
    ise_tool coregen -p coregen.cgp -b ddr3.xco
    cd $work
    set src [file join $ip ddr3 user_design rtl]
    set input [open [file join $src ddr3.v] r]
    set wrapper [read $input]
    close $input
    # Feed the MIG PLL directly from the 50 MHz oscillator. 50 * 25 / 2 =
    # 625 MHz for the serializer, 312.5 MHz at DDR CK (3200 ps in mig.prj).
    # CLKOUT2 provides a 25 MHz fabric reference; CLKOUT3 clocks calibration.
    set clocks [list C3_INCLK_PERIOD 20000 C3_CLKFBOUT_MULT 25 C3_DIVCLK_DIVIDE 2 \
        C3_CLKOUT0_DIVIDE 1 C3_CLKOUT1_DIVIDE 1 C3_CLKOUT2_DIVIDE 25 C3_CLKOUT3_DIVIDE 8]
    foreach {param value} $clocks {
        set pattern [format {(localparam\s+%s\s*=\s*)[^;]*;} $param]
        if {[regsub $pattern $wrapper "\\1${value};" wrapper] != 1} {
            error "MIG clock parameter missing: $param"
        }
    }
    set output [open [file join $ip atk_ddr3.v] w]
    puts $output $wrapper
    close $output
    set source_files [list ${top}.v [file join $ip atk_ddr3.v] [file join $src infrastructure.v] [file join $src memc_wrapper.v]]
    lappend source_files {*}[lsort [glob [file join $src mcb_controller *.v]]]
}
# Store the constraints alongside their synthesized netlist so fpga-impl can run separately.
proc board_post_synth {} {
    global board_dir work
    set target [open [file join $work implementation.ucf] w]
    set files [list pins.ucf]
    if {[info exists ::env(J2_ATK_UDI)] && $::env(J2_ATK_UDI) eq "1"} {
        lappend files udi.ucf
    }
    foreach name $files {
        set input [open [file join $board_dir $name] r]
        puts $target [read $input]
        close $input
    }
    close $target
}
proc board_pre_impl {} {
    global work ucf_file
    set combined [file join $work implementation.ucf]
    if {[file exists $combined]} { set ucf_file $combined }
}
source [file join $::env(J2_FPGA_TOOLS) ise.tcl]
fpga_run
