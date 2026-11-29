# The CPU strap and every compilation/link step use the same selection.
J2_ENDIAN ?= big
ifeq ($(J2_ENDIAN),big)
ENDIAN := -mb
ENDIAN_DIR :=
else ifeq ($(J2_ENDIAN),little)
ENDIAN := -ml
AS_ENDIAN := -Wa,--defsym,J2_LITTLE_ENDIAN=1
ENDIAN_DIR := /little
else
$(error J2_ENDIAN must be big or little)
endif
export J2_ENDIAN

# EI_DATA is checked before objcopy discards the ELF header.
check_elf_endian = LC_ALL=C $(CROSS)readelf -h "$<" | grep -Eq 'Data:.*$(J2_ENDIAN) endian' || \
	{ echo "Expected a $(J2_ENDIAN)-endian ELF at $<" >&2; exit 1; }

# Explicit OUT overrides can reuse a directory across modes. Recompile objects
# only when the selected flags change, even if an older binary already exists.
.PHONY: FORCE_J2_ENDIAN
.PRECIOUS: %/.j2-endian
%/.j2-endian: FORCE_J2_ENDIAN
	@mkdir -p "$(@D)"
	@if ! grep -qxF -- '$(ENDIAN)' "$@" 2>/dev/null; then printf '%s\n' '$(ENDIAN)' > "$@"; fi
