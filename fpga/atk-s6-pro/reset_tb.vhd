library ieee;
use ieee.std_logic_1164.all;

entity atk_reset_tb is end;

architecture bench of atk_reset_tb is
  signal clk : std_logic := '0';
  signal reset_n : std_logic := '1';
  signal locked : std_logic := '0';
  signal reset : std_logic;
  signal running : boolean := true;
  signal half_period : time := 15.625 ns;
begin
  dut : entity work.atk_system_reset port map(clk, reset_n, locked, reset);

  clock_driver : process
  begin
    wait for half_period;
    if running then clk <= not clk; else clk <= '0'; end if;
  end process;

  release_check : process(reset)
  begin
    if falling_edge(reset) then
      assert clk = '1' and clk'last_event < 1 ns
        report "Reset released outside a rising SoC clock edge" severity failure;
    end if;
  end process;

  stimulus : process
    procedure await_release is
    begin
      for i in 1 to 256 loop
        wait until rising_edge(clk);
        wait for 1 ns;
        exit when reset = '0';
      end loop;
      assert reset = '0' report "Reset failed to release" severity failure;
    end procedure;
    procedure restart_clock is
    begin
      running <= true;
      for i in 1 to 8 loop
        wait until rising_edge(clk);
        wait for 1 ns;
        assert reset = '1' report "Reset released before IP acknowledged the request" severity failure;
      end loop;
      await_release;
    end procedure;
  begin
    wait for 3 us;
    assert reset = '1' report "Released before lock at power-up" severity failure;
    locked <= '1';
    await_release;
    wait until falling_edge(clk);
    running <= false;
    wait for 1 us;
    locked <= '0';
    wait for 100 ns;
    assert reset = '1' report "Missed lock loss with clock stopped" severity failure;
    locked <= '1';
    wait for 1 us;
    assert reset = '1' report "Released with clock stopped" severity failure;
    restart_clock;
    -- The 25 MHz bypass uses the same IP with MIG readiness as its lock input.
    half_period <= 20 ns;
    wait until falling_edge(clk);
    running <= false;
    reset_n <= '0';
    wait for 3 us;
    assert reset = '1' report "Button failed to hold reset" severity failure;
    reset_n <= '1';
    wait for 1 us;
    assert reset = '1' report "Missed button pulse with clock stopped" severity failure;
    restart_clock;
    report "ATK_RESET_PASS" severity note;
    wait;
  end process;
end architecture;
