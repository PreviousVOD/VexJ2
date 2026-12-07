set generator j2.Generate_AtkS6Pro
set top j2_atk_s6_pro
set board_part xc6slx16-2-ftg256
set ucf_file pins.ucf

proc board_prepare {} {
    global board_dir board_soc_clock_period work top source_files
    set hz [expr {round(1e9 / $board_soc_clock_period)}]
    set divide [expr {round(600e6 / $hz)}]
    if {$divide < 1 || $divide > 128 || round(600e6 / $divide) != $hz} {
        error "J2_CLOCK_HZ must be a realizable integer divider of the 600 MHz PLL VCO"
    }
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
    # The generated wrapper assumes a memory-rate reference input. Use the
    # 50 MHz oscillator directly. CLKOUT0/1 stay at 600 MHz for BUFPLL_MCB,
    # CLKOUT3 stays at 75 MHz for calibration, and CLKOUT2 clocks P0 and J2.
    # MIG leaves the output dividers blank for this memory period. Use the
    # oscillator period directly to avoid rounding 3333 ps back to 19998 ps.
    set clocks [list C3_INCLK_PERIOD 20000 C3_CLKFBOUT_MULT 12 \
        C3_CLKOUT0_DIVIDE 1 C3_CLKOUT1_DIVIDE 1 \
        C3_CLKOUT2_DIVIDE $divide C3_CLKOUT3_DIVIDE 8]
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
source [file join $::env(J2_FPGA_TOOLS) ise.tcl]
fpga_run
