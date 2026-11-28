# The board entry point sources a vendor flow, then calls fpga_run.
set action $::env(J2_FPGA_ACTION)
if {$action ne "describe"} {
    source $::env(J2_FPGA_CONFIG)
}

# Report only the settings the host launcher uses, then stop before vendor commands.
proc fpga_describe {vendor args} {
    fconfigure stdout -encoding utf-8 -translation lf
    puts -nonewline stdout "vendor\0$vendor\0"
    foreach name {rtl_dir work_dir report_dir} {
        if {[info exists ::$name]} { lappend args $name }
    }
    foreach name [concat {generator top} $args] {
        puts -nonewline stdout "$name\0[set ::$name]\0"
    }
    exit
}

proc fpga_hook {name} {
    if {[llength [info procs $name]]} { uplevel #0 $name }
}
proc fpga_pass {path message} {
    set stream [open $path w]
    puts $stream $message
    close $stream
}
