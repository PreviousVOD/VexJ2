set use_pll 1
if {[info exists ::env(J2_USE_PLL)]} { set use_pll $::env(J2_USE_PLL) }
set generator j2.Generate_TangPrimer
set top j2_tang_primer
set project_file j2_tang_primer.al
set adc_file j2_tang_primer.adc
set sdc_template j2_tang_primer.sdc.in
set rtl_dir build/spinal/verilog-fpga
set work_dir build/fpga/tang-primer
set report_dir build/logs/td_verilog

source [file join $::env(J2_FPGA_TOOLS) anlogic.tcl]
fpga_run
