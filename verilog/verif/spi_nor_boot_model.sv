`timescale 1ns/1ps

// Read-side W25Q/XT25F model for booting the real ROM and a packed XIP application.
// A nonzero initial protection field catches firmware that clears the status
// registers to enable quad reads on the shared configuration flash.
module spi_nor_boot_model #(parameter bit [23:0] JEDEC_ID = 24'h0b4017)(input wire cs_n, clk, inout wire [3:0] dq);
    localparam int APP_BASE = 'h100000;
    byte unsigned app [0:'hfffff];
    string filename;
    initial begin
        if (!$value$plusargs("image=%s", filename)) $fatal(1, "Missing XIP image");
        begin
            int fd, count;
            fd = $fopen(filename, "rb");
            if (!fd) $fatal(1, "Cannot open %s", filename);
            foreach (app[i]) app[i] = 'hff;
            count = $fread(app, fd);
            if (count < 34) $fatal(1, "Invalid XIP image length");
            $fclose(fd);
        end
    end

    int n;
    bit [7:0] opcode, sr1 = 'h1c, sr2 = 'h40, shifted;
    bit [23:0] address;
    bit volatile_enable;
    bit [3:0] drive, value;
    for (genvar i = 0; i < 4; i++)
        assign dq[i] = !cs_n && drive[i] ? value[i] : 1'bz;

    always @(posedge clk or posedge cs_n) begin
        if (cs_n) begin
            if (n == 8 && opcode == 'h50) volatile_enable = 1;
            if (opcode == 'h01 && n == 24) begin
                if (!volatile_enable || shifted != (sr2 | 2)) $fatal(1, "Unsafe QE update");
                sr2 = shifted;
                volatile_enable = 0;
            end
            n = 0;
            opcode = 0;
            address = 0;
        end else begin
            shifted = {shifted[6:0], dq[0]};
            if (n == 7) opcode = shifted;
            if (opcode == 'h03 && n >= 8 && n < 32) address = {address[22:0], dq[0]};
            if (opcode == 'heb && n >= 8 && n < 14) address = {address[19:0], dq};
            if (opcode == 'h01 && n == 15 && shifted != sr1) $fatal(1, "Flash protection changed");
            n++;
        end
    end

    function automatic byte unsigned read_app(int addr);
        if (address < APP_BASE || address >= APP_BASE + $size(app))
            $fatal(1, "Flash command outside the application partition at %06x", address);
        // The flash presents the next byte before CS rises after the last read.
        if (addr >= APP_BASE + $size(app)) return 8'hff;
        return app[addr - APP_BASE];
    endfunction

    always @(negedge clk or posedge cs_n) begin
        int index;
        byte unsigned data_byte;
        drive = 0;
        value = 0;
        if (!cs_n && n >= 8) begin
            case (opcode)
                'h9f, 'h05, 'h35, 'h03: begin
                    index = n - 8;
                    case (opcode)
                        'h9f: data_byte = 8'(JEDEC_ID >> (16 - 8 * (index / 8 % 3)));
                        'h05: data_byte = sr1;
                        'h35: data_byte = sr2;
                        'h03: if (n >= 32) data_byte = read_app(int'(address) + (n - 32) / 8);
                    endcase
                    if (opcode != 'h03 || n >= 32) begin
                        drive = 4'b0010;
                        value[1] = data_byte[7 - index % 8];
                    end
                end
                'heb: if (n >= 20) begin // 6 address, 2 mode and 4 dummy clocks
                    if (!sr2[1]) $fatal(1, "Quad read with QE clear");
                    data_byte = read_app(int'(address) + (n - 20) / 2);
                    drive = 4'b1111;
                    value = n[0] ? data_byte[3:0] : data_byte[7:4];
                end
                'hff, 'h50, 'h01: ; // Exit continuous read and enable volatile QE.
                default: $fatal(1, "Unexpected flash command %02x", opcode);
            endcase
        end
    end
endmodule
