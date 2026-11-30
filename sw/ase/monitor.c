#include <stdbool.h>
#include <stdint.h>

/* App */
#include "j2_mmio.h"
#include "j2_ubc_regs.h"

#define J2_ASE_ERROR 0xbad00000u
#define J2_ASE_STACK 0xe0010c00u
#define J2_ASE_END   (J2_ASE_RAM_BASE + J2_ASE_RAM_BYTES)
#define J2_UDI_BASE  0xe0000100u

enum ase_command {
    GET_VERSION,
    WRITE_MEMORY,
    READ_MEMORY,
    WRITE_BLOCK,
    READ_BLOCK,
    WRITE_REGISTER,
    READ_REGISTER,
    EXEC_INSN,
    EXEC_SEQUENCE,
    GO
};

struct udi_registers {
    struct j2_le32 instruction, handshake, data, status, pc, sr, sp;
};

static volatile struct udi_registers *const udi = (void *)J2_UDI_BASE;
extern volatile uint32_t                    ase_last_error, ase_access_fault;
extern char                                 ase_workspace_end[];
typedef uint32_t (*operation)(uintptr_t, uint32_t);
extern uint32_t ase_call(operation function, uintptr_t first, uint32_t second);

/* An eight-bit count plus the return instruction and its delay slot. */
static volatile uint16_t opcodes[255 + 2] __attribute__((aligned(4)));

static uint32_t exchange(uint32_t reply) {
    udi->data.value      = reply;
    udi->handshake.value = 1;
    while (udi->handshake.value) {
    }

    return udi->data.value;
}

static uint32_t reject(void) {
    ase_last_error = J2_ASE_ERROR;

    return J2_ASE_ERROR;
}

/* OpenOCD programs hardware breakpoints and reads saved context by register
 * value. These two private APB banks accept word accesses only. */
static bool debug_register(uintptr_t address) {
    return address >= J2_UDI_BASE && address < J2_USER_UBC_BASE;
}

static uint32_t read_unit(uintptr_t address, uint32_t width) {
    if (width == 1) {
        return *(volatile uint8_t *)address;
    }

    if (width == 2) {
        return *(volatile uint16_t *)address;
    }

    if (debug_register(address)) {
        return J2_LE32(address);
    }

    return *(volatile uint32_t *)address;
}

/* Split write widths so each guarded call needs just two arguments. */
static uint32_t write_byte(uintptr_t address, uint32_t data) {
    *(volatile uint8_t *)address = data >> 24;

    return 0;
}

static uint32_t write_half(uintptr_t address, uint32_t data) {
    *(volatile uint16_t *)address = data >> 16;

    return 0;
}

static uint32_t write_long(uintptr_t address, uint32_t data) {
    if (debug_register(address)) {
        J2_LE32(address) = data;
    } else {
        *(volatile uint32_t *)address = data;
    }

    return 0;
}

static bool private_write(uintptr_t address) {
    if (address >= J2_ASE_RAM_BASE && address < (uintptr_t)ase_workspace_end) {
        return true;
    }

    if (address >= J2_ASE_STACK && address < J2_ASE_END) {
        return true;
    }

    return address == (uintptr_t)&udi->handshake || address == (uintptr_t)&udi->data;
}

/* The last read result doubles as the reply to the next command. */
static uint32_t memory_command(unsigned command, unsigned parameter) {
    const bool     write   = command == WRITE_MEMORY || command == WRITE_BLOCK;
    const unsigned width   = parameter == 0 ? 1 : parameter == 1 ? 2 : 4;
    uintptr_t      address = exchange(0);
    uintptr_t      end     = address;
    if (command == WRITE_BLOCK || command == READ_BLOCK) {
        end = exchange(0);
    }

    if (end < address || ((end - address) & (width - 1))) {
        return reject();
    }

    static const operation stores[] = {write_byte, write_half, write_long};
    const operation        store    = stores[parameter < 2 ? parameter : 2];
    bool                   failed   = (address & (width - 1)) != 0;
    uint32_t               reply    = 0;
    for (;;) {
        if (write) {
            uint32_t data = exchange(reply);
            if (address == (uintptr_t)&ase_last_error && width == 4 && data == 0 && !failed) {
                ase_last_error = 0;
                reply          = 0;
            } else if (failed || private_write(address)) {
                reply  = reject();
                failed = true;
            } else {
                reply  = ase_call(store, address, data);
                failed = reply == J2_ASE_ERROR;
            }
        } else if (failed) {
            reply = reject();
        } else {
            reply = ase_call(read_unit, address, width);
            /* A valid word can equal J2_ASE_ERROR. The separate guard flag
             * distinguishes that value from an exception. */
            failed = ase_access_fault != 0;
        }

        if (address == end) {
            return reply;
        }

        if (!write) {
            exchange(reply);
        }
        address += width;
    }
}

static uint32_t register_command(uint32_t *frame, unsigned index, bool write) {
    uint32_t value = write ? exchange(0) : 0;
    if (index >= 23) {
        return reject();
    }

    if (write) {
        if (index == 11 && (value & 1)) {
            return reject();
        }

        frame[index] = value;

        return 0;
    }

    return frame[index];
}

static uint32_t execute(unsigned count) {
    for (unsigned i = 0; i < count; ++i) {
        opcodes[i] = exchange(0) >> 16;
    }
    opcodes[count]     = 0x000b;
    opcodes[count + 1] = 0x0009;
    uint32_t input     = exchange(0);
    /* The injected MOV.L reads and writes this scratch word in CPU byte order.
     * Normal scan exchanges resume after the sequence returns. */
    volatile uint32_t *operand = (volatile uint32_t *)(J2_UDI_BASE + 8);
    *operand                   = input;
    ase_call((operation)(uintptr_t)opcodes, (uintptr_t)operand, (uintptr_t)(operand + 1));
    if (ase_access_fault) {
        return J2_ASE_ERROR;
    }

    return *operand;
}

void ase_monitor(uint32_t *frame, uint32_t reason) {
    uint32_t reply = 0x42524b00u | reason;
    ase_last_error = 0;
    for (;;) {
        uint32_t word      = exchange(reply);
        unsigned command   = (word >> 16) & 255;
        unsigned parameter = word >> 24;
        switch (command) {
            case GET_VERSION:
                reply = 0x54471020u;
                break;

            case WRITE_MEMORY:
            case READ_MEMORY:
            case WRITE_BLOCK:
            case READ_BLOCK:
                reply = memory_command(command, parameter);
                break;

            case WRITE_REGISTER:
            case READ_REGISTER:
                reply = register_command(frame, parameter, command == WRITE_REGISTER);
                break;

            case EXEC_INSN:
                reply = execute(1);
                break;

            case EXEC_SEQUENCE:
                reply = execute(parameter);
                break;

            case GO:
                return;

            default:
                reply = reject();
                break;
        }
    }
}
