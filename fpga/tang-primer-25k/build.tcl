set generator j2.Generate_TangPrimer25K
set top j2_tang_primer_25k
set device GW5A-25B
set board_part GW5A-LV25MG121NC1/I0
set cable_index 5
# UG714 table 5-1: wakeup (30) and done_final (13).
set program_done_mask 0x40002000
set timing_clocks {sys_clk soc_clk}

proc board_prepare {} {
    global action work board_dir board_soc_clock_period
    set clock_mhz [expr {round(1000.0 / $board_soc_clock_period)}]
    set ratios [dict create 25 {-divide_by 2} 32 {-multiply_by 16 -divide_by 25}]
    set template [open [file join $board_dir timing.sdc.in] r]
    set constraints [string map [list @pll_ratio@ [dict get $ratios $clock_mhz]] [read $template]]
    close $template
    set sdc [open [file join $work timing.sdc] w]
    puts -nonewline $sdc $constraints
    close $sdc
    add_file -type sdc [file join $work timing.sdc]
    if {$action ne "implement"} {
        # The IP generator needs an open project. Run it in a separate Gowin shell.
        exec [info nameofexecutable] [file join $board_dir pll.tcl] >@stdout 2>@stderr
        set ip [file join $work clock_ip]
        foreach file {primer25k_pll/primer25k_pll.v primer25k_pll/primer25k_pll_mod.v src/pll_init.v} {
            add_file -type verilog [file join $ip $file]
        }
    }
    # E2 and the Dock UART share configuration functions after startup.
    # J3 DQ12 and DQ13 share the configuration I2C pins.
    # The boot ROM takes over the core board configuration flash after startup.
    set_option -use_mspi_as_gpio 1
    set_option -use_i2c_as_gpio 1
    set_option -use_cpu_as_gpio 1
    set_option -use_sspi_as_gpio 1
}
source [file join $::env(J2_FPGA_TOOLS) gowin.tcl]
fpga_run
