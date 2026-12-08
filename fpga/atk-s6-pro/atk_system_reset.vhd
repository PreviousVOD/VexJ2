library ieee;
use ieee.std_logic_1164.all;
library proc_sys_reset_v3_00_a;

entity atk_system_reset is
  port (clk, reset_n, locked : in std_logic; reset : out std_logic);
end entity;

architecture rtl of atk_system_reset is
  signal peripheral_reset : std_logic_vector(0 to 0);
  signal ready : std_logic_vector(1 downto 0) := "00";
  attribute ASYNC_REG : string;
  attribute ASYNC_REG of ready : signal is "TRUE";
begin
  -- The MIG/DCM can stop the SoC clock on a button press or loss of lock.
  -- Hold the request until the clock returns and the IP acknowledges reset.
  process(clk, reset_n, locked)
  begin
    if reset_n = '0' or locked = '0' then
      ready <= "00";
    elsif rising_edge(clk) then
      ready <= ready(0) & (ready(0) or peripheral_reset(0));
    end if;
  end process;
  reset <= (not ready(1)) or peripheral_reset(0);

  controller : entity proc_sys_reset_v3_00_a.proc_sys_reset
    generic map (C_EXT_RESET_HIGH => '0')
    port map (
      Slowest_sync_clk => clk, Ext_Reset_In => reset_n,
      Aux_Reset_In => '0', MB_Debug_Sys_Rst => '0', Dcm_locked => ready(1),
      Core_Reset_Req_0 => '0', Chip_Reset_Req_0 => '0', System_Reset_Req_0 => '0',
      Core_Reset_Req_1 => '0', Chip_Reset_Req_1 => '0', System_Reset_Req_1 => '0',
      RstcPPCresetcore_0 => open, RstcPPCresetchip_0 => open, RstcPPCresetsys_0 => open,
      RstcPPCresetcore_1 => open, RstcPPCresetchip_1 => open, RstcPPCresetsys_1 => open,
      MB_Reset => open, Bus_Struct_Reset => open, Peripheral_Reset => peripheral_reset,
      Interconnect_aresetn => open, Peripheral_aresetn => open
    );
end architecture;
