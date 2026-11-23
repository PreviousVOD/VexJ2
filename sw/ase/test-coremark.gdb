set pagination off
set confirm off
set trust-readonly-sections off
compare-sections
if $pc != &coremark_start
  echo GDB load did not set PC to the ELF entry point.\n
  quit 1
end

# The linker reserves the upper 8 KiB of application RAM for the stack.
set $stack_base = $stack_limit - 0x2000

define check_coremark_stop
  if $pc != $arg0
    echo Unexpected application PC.\n
    quit 1
  end
  info registers
  printf "SR=0x%08x VBR=0x%08x\n", $sr, $vbr
  if (unsigned int)$sp < $stack_base || (unsigned int)$sp > $stack_limit || ((unsigned int)$sp & 3)
    echo Invalid application stack pointer.\n
    quit 1
  end
  if $vbr != &coremark_vectors
    echo Unexpected application vector base.\n
    quit 1
  end
end

hbreak *&iterate
continue
check_coremark_stop &iterate
if (unsigned int)$r4 < $stack_base || (unsigned int)$r4 >= $stack_limit
  echo Invalid CoreMark results pointer in R4.\n
  quit 1
end
delete breakpoints

hbreak *&core_bench_matrix
continue
check_coremark_stop &core_bench_matrix
delete breakpoints

hbreak *&coremark_done
continue
check_coremark_stop &coremark_done
delete breakpoints
