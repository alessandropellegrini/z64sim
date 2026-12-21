/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64sim.controller;

import it.uniroma2.pellegrini.z64sim.PropertyBroker;
import it.uniroma2.pellegrini.z64sim.assembler.Assembler;
import it.uniroma2.pellegrini.z64sim.assembler.ParseException;
import it.uniroma2.pellegrini.z64sim.controller.exceptions.SimulatorException;
import it.uniroma2.pellegrini.z64sim.isa.instructions.Instruction;
import it.uniroma2.pellegrini.z64sim.isa.operands.Operand;
import it.uniroma2.pellegrini.z64sim.isa.operands.OperandImmediate;
import it.uniroma2.pellegrini.z64sim.isa.operands.OperandMemory;
import it.uniroma2.pellegrini.z64sim.isa.operands.OperandRegister;
import it.uniroma2.pellegrini.z64sim.model.CpuState;
import it.uniroma2.pellegrini.z64sim.model.DeviceMapping;
import it.uniroma2.pellegrini.z64sim.model.Devices;
import it.uniroma2.pellegrini.z64sim.model.Memory;
import it.uniroma2.pellegrini.z64sim.model.MemoryElement;
import it.uniroma2.pellegrini.z64sim.model.Program;
import it.uniroma2.pellegrini.z64sim.util.log.Logger;
import it.uniroma2.pellegrini.z64sim.util.log.LoggerFactory;

import it.uniroma2.pellegrini.z64sim.view.MainWindow;
import it.uniroma2.pellegrini.z64sim.view.components.RegisterBank;

import javax.swing.*;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;

/**
 * @author Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 */
public class SimulatorController extends Controller {
    private static final Logger log = LoggerFactory.getLogger();
    private static SimulatorController instance;

    private final CpuState cpuState = new CpuState();
    private Program program;
    private RegisterBank cpuView;

    // Timer-driven simulation: each tick executes one instruction on the EDT,
    // yielding between ticks so the GUI stays responsive.
    private Timer simulationTimer;
    private int timerDelayMs = 0;
    private boolean devicesStarted = false;
    public boolean halted = false;

    private SimulatorController() {
    }

    public static void init() {
        instance = new SimulatorController();
    }

    /**
     * Load a program for execution without GUI interaction.
     * Sets the program in memory, initialises RIP to _start and RSP to the end of memory.
     *
     * @param program the assembled program
     */
    public static void loadProgram(Program program) {
        SimulatorController sc = getInstance();
        sc.program = program;
        Memory.setProgram(program);
        sc.stopDevices();
        sc.resetCpuState();
    }

    public static SimulatorController getInstance() {
        if(instance == null) init();
        return instance;
    }

    public static void setCpuView(RegisterBank cpuView) {
        getInstance().cpuView = cpuView;
        // Bind the view to the model for reactive updates
        cpuView.bind(getInstance().cpuState);
    }

    public static void displaceRIP(int displacement) {
        long rip = getInstance().cpuState.getRIP();
        setRIP(rip + displacement);

    }

    public static Long getRIP() {
        return getInstance().cpuState.getRIP();
    }


    // TODO: move to a dedicated class
    public static long computeAddressingMode(OperandMemory op) {
        final int displacement = op.getDisplacement();
        final long base = op.getBase(); // TODO: long?!
        final int index = op.getIndex();
        final int scale = op.getScale();

        final long baseValue = base != -1 ? getInstance().cpuState.getRegisterValue((int) base) : 0;
        final long indexValue = index != -1 ? getInstance().cpuState.getRegisterValue(index) : 0;

        long address = scale != -1 ? indexValue * scale : 0;
        address += baseValue;
        address += displacement;
        return address;
    }

    public static Long getOperandValue(Operand op) throws SimulatorException {
        if(op instanceof OperandRegister) {
            return getInstance().cpuState.getRegisterValue(((OperandRegister) op).getRegister());
        }
        if(op instanceof OperandImmediate) {
            return ((OperandImmediate) op).getValue();
        }
        if(op instanceof OperandMemory) {
            long address = computeAddressingMode((OperandMemory) op);

            long memoryValue = 0;

            try {
                switch(op.getSize()) {
                    case -1:
                        memoryValue = address;
                        break;
                    case 1:
                        memoryValue = Memory.getValueAt(address) & 0xFF;
                        break;
                    case 2:
                        long b0 = Memory.getValueAt(address) & 0xFF;
                        long b1 = Memory.getValueAt(address + 1) & 0xFF;
                        memoryValue = b0 | (b1 << 8);
                        break;
                    case 4:
                        b0 = Memory.getValueAt(address) & 0xFF;
                        b1 = Memory.getValueAt(address + 1) & 0xFF;
                        long b2 = Memory.getValueAt(address + 2) & 0xFF;
                        long b3 = Memory.getValueAt(address + 3) & 0xFF;
                        memoryValue = b0 | (b1 << 8) | (b2 << 16) | (b3 << 24);
                        break;
                    case 8:
                        b0 = Memory.getValueAt(address) & 0xFF;
                        b1 = Memory.getValueAt(address + 1) & 0xFF;
                        b2 = Memory.getValueAt(address + 2) & 0xFF;
                        b3 = Memory.getValueAt(address + 3) & 0xFF;
                        long b4 = Memory.getValueAt(address + 4) & 0xFF;
                        long b5 = Memory.getValueAt(address + 5) & 0xFF;
                        long b6 = Memory.getValueAt(address + 6) & 0xFF;
                        long b7 = Memory.getValueAt(address + 7) & 0xFF;
                        memoryValue = b0 | (b1 << 8) | (b2 << 16) | (b3 << 24) | (b4 << 32) | (b5 << 40) | (b6 << 48) | (b7 << 56);
                        break;
                }
            } catch(NullPointerException e) {
                log.error("Memory access violation at address 0x" + Long.toHexString(address).toUpperCase());
                throw new SimulatorException("Memory access violation at address 0x" + Long.toHexString(address).toUpperCase());
            }

            return memoryValue;
        }

        return null;
    }

    public static void setOperandValue(Operand destination, Long srcValue) {
        if(destination instanceof OperandRegister) {
            getInstance().cpuState.setRegisterValue(((OperandRegister) destination).getRegister(), srcValue);
            // No manual UI refresh needed — PropertyChangeSupport handles it
        }
        if(destination instanceof OperandMemory) {
            long address = computeAddressingMode((OperandMemory) destination);

            switch(destination.getSize()) {
                case 1:
                    Memory.setValueAt(address, srcValue.byteValue());
                    break;
                case 2:
                    Memory.setValueAt(address, srcValue.byteValue());
                    Memory.setValueAt(address + 1, (byte) (srcValue >> 8));
                    break;
                case 4:
                    Memory.setValueAt(address, srcValue.byteValue());
                    Memory.setValueAt(address + 1, (byte) (srcValue >> 8));
                    Memory.setValueAt(address + 2, (byte) (srcValue >> 16));
                    Memory.setValueAt(address + 3, (byte) (srcValue >> 24));
                    break;
                case 8:
                    Memory.setValueAt(address, srcValue.byteValue());
                    Memory.setValueAt(address + 1, (byte) (srcValue >> 8));
                    Memory.setValueAt(address + 2, (byte) (srcValue >> 16));
                    Memory.setValueAt(address + 3, (byte) (srcValue >> 24));
                    Memory.setValueAt(address + 4, (byte) (srcValue >> 32));
                    Memory.setValueAt(address + 5, (byte) (srcValue >> 40));
                    Memory.setValueAt(address + 6, (byte) (srcValue >> 48));
                    Memory.setValueAt(address + 7, (byte) (srcValue >> 56));
                    break;
            }
            // TODO: highlight in a different color the memory cells that have been modified
//            Memory.selectAddress(address);
        }
    }

    public static CpuState getCpuState() {
        return getInstance().cpuState;
    }


    public static void setCF(boolean value) {
        getInstance().cpuState.setCF(value);
    }

    public static void setZF(boolean value) {
        getInstance().cpuState.setZF(value);
    }

    public static void setSF(boolean value) {
        getInstance().cpuState.setSF(value);
    }

    public static void setOF(boolean value) {
        getInstance().cpuState.setOF(value);
    }

    public static void setPF(boolean value) {
        getInstance().cpuState.setPF(value);
    }

    public static void setDF(boolean value) {
        getInstance().cpuState.setDF(value);
    }

    public static void setIF(boolean value) {
        getInstance().cpuState.setIF(value);
    }

    public static boolean getCF() {
        return getInstance().cpuState.getCF();
    }

    public static boolean getZF() {
        return getInstance().cpuState.getZF();
    }

    public static boolean getSF() {
        return getInstance().cpuState.getSF();
    }

    public static boolean getOF() {
        return getInstance().cpuState.getOF();
    }

    public static boolean getPF() {
        return getInstance().cpuState.getPF();
    }

    public static boolean getDF() {
        return getInstance().cpuState.getDF();
    }

    public static boolean getIF() {
        return getInstance().cpuState.getIF();
    }

    /**
     * Assembles the program from the editor on a background thread using SwingWorker.
     * The editor text is captured on the EDT before dispatching to background.
     */
    public static void assembleProgram() {
        String code = MainWindow.getCode();

        new SwingWorker<Void, Void>() {
            private Program assembledProgram;
            private String output;
            private boolean success;

            @Override
            protected Void doInBackground() {
                Assembler a = new Assembler(code);
                try {
                    a.Program();
                } catch(ParseException ignored) {
                } catch(RuntimeException e) {
                    SwingUtilities.invokeLater(() ->
                        JOptionPane.showMessageDialog(null, PropertyBroker.getMessageFromBundle("internal.error.0", e.getClass().getSimpleName()), PropertyBroker.getMessageFromBundle("dialog.error"), JOptionPane.ERROR_MESSAGE)
                    );
                }

                List<String> syntaxErrors = new ArrayList<>(a.getSyntaxErrors());

                StringBuilder assemblerOutput = new StringBuilder();
                if(syntaxErrors.isEmpty()) {
                    assemblerOutput.append(PropertyBroker.getMessageFromBundle("gui.assembly.successful"));
                    this.output = assemblerOutput.toString();
                    this.assembledProgram = a.getProgram();
                    this.success = true;
                } else {
                    assemblerOutput.append(PropertyBroker.getMessageFromBundle("gui.assembly.failed.with.0.errors", syntaxErrors.size()))
                                   .append("\n\n");
                    for(String e : syntaxErrors) {
                        assemblerOutput.append(e).append("\n");
                    }
                    this.output = assemblerOutput.toString();
                    this.success = false;
                }
                return null;
            }

            @Override
            protected void done() {
                // Back on the EDT — update UI and model
                MainWindow.compileResult(output);
                if(success && assembledProgram != null) {
                    SimulatorController sc = getInstance();
                    sc.program = assembledProgram;
                    Memory.setProgram(sc.program);
                    sc.stopDevices();
                    sc.resetCpuState();
                }
            }
        }.execute();
    }

    /**
     * Execute a single instruction step directly on the EDT.
     * A single instruction executes fast enough to not block the event dispatch thread.
     */
    public static void step() {
        SimulatorController sc = getInstance();
        sc.startDevicesIfNeeded();
        try {
            sc.stepInstruction();
        } catch (SimulatorException e) {
            sc.stopDevices();
            showRuntimeError(e.getMessage());
        } catch (RuntimeException e) {
            sc.stopDevices();
            String error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            showRuntimeError(PropertyBroker.getMessageFromBundle("runtime.error.0.at.1", error,
                    Long.toHexString(sc.cpuState.getRIP())));
        }
        Memory.selectAddress(sc.cpuState.getRIP());
    }

    /**
     * Reset the CPU state to initial values:
     * all general-purpose registers to 0, flags to default (2L),
     * halted to false, RSP to the top of memory, and RIP to the program entry point (_start).
     */
    public static void resetCpuState() {
        SimulatorController sc = getInstance();
        sc.cpuState.reset();
        sc.halted = false;
        if (sc.program != null && sc.program._start != null) {
            long start = sc.program._start.getTarget();
            sc.cpuState.setRIP(start);
            sc.cpuState.setRSP((long) sc.program.getLargestAddress());
            Memory.selectAddress(start);
        }
    }

    /**
     * Run the program continuously using a Swing Timer.
     * Each timer tick executes one instruction on the EDT, then yields so the GUI
     * can process other events (button clicks, repaints, etc.). This keeps the
     * interface responsive and allows stop() to work via a normal button click.
     *
     * Calling run resets the CPU state before starting execution.
     */
    public static void run() {
        SimulatorController sc = getInstance();
        if (sc.program == null) return;
        if (sc.simulationTimer != null && sc.simulationTimer.isRunning()) {
            sc.simulationTimer.stop();
        }

        sc.stopDevices();
        sc.resetCpuState();
        sc.startDevicesIfNeeded();

        sc.simulationTimer = new Timer(sc.timerDelayMs, e -> {
            try {
                sc.stepInstruction();
                Memory.selectAddress(sc.cpuState.getRIP());
                if (sc.halted && !sc.cpuState.getIF()) {
                    sc.simulationTimer.stop();
                }
            } catch (SimulatorException ex) {
                sc.simulationTimer.stop();
                sc.stopDevices();
                Memory.selectAddress(sc.cpuState.getRIP());
                showRuntimeError(ex.getMessage());
            } catch (RuntimeException ex) {
                sc.simulationTimer.stop();
                sc.stopDevices();
                Memory.selectAddress(sc.cpuState.getRIP());
                String error = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
                showRuntimeError(PropertyBroker.getMessageFromBundle("runtime.error.0.at.1", error,
                        Long.toHexString(sc.cpuState.getRIP())));
            }
        });
        sc.simulationTimer.start();
    }

    /**
     * Update the timer delay (in milliseconds) controlling simulation speed.
     * If a simulation is currently running, the delay is applied immediately.
     *
     * @param delayMs delay between steps, 0 = maximum speed
     */
    public static void setTimerDelay(int delayMs) {
        SimulatorController sc = getInstance();
        sc.timerDelayMs = delayMs;
        if (sc.simulationTimer != null && sc.simulationTimer.isRunning()) {
            sc.simulationTimer.setDelay(delayMs);
        }
    }

    /**
     * Stop a running simulation by stopping the timer.
     */
    public static void stop() {
        SimulatorController sc = getInstance();
        if (sc.simulationTimer != null && sc.simulationTimer.isRunning()) {
            sc.simulationTimer.stop();
        }
        sc.halted = false;
        sc.cpuState.setHalted(false);
        sc.stopDevices();
    }

    /**
     * Notify all registered devices that the simulation has started,
     * but only on the first call after assembly.
     */
    private void startDevicesIfNeeded() {
        if (!devicesStarted) {
            devicesStarted = true;
            Devices.getInstance().notifySimulationStart();
        }
    }

    /**
     * Notify all registered devices that the simulation has stopped
     * and reset the flag so they will be re-started on the next run.
     */
    private void stopDevices() {
        if (devicesStarted) {
            devicesStarted = false;
            Devices.getInstance().notifySimulationStop();
        }
    }

    private static void showRuntimeError(String message) {
        JOptionPane.showMessageDialog(null, message,
                PropertyBroker.getMessageFromBundle("dialog.error"), JOptionPane.ERROR_MESSAGE);
    }

    /**
     * Execute a single instruction step.
     * <p>
     * If the CPU is halted (by {@code hlt}), no instruction is fetched.
     * The method still checks for pending interrupts — if one arrives,
     * the CPU exits the halted state and the interrupt handler runs.
     *
     * @throws SimulatorException if an error occurs (e.g. RIP points to data)
     */
    public void stepInstruction() throws SimulatorException {
        if(this.program == null) return;

        if (halted) {
            // CPU is halted — skip fetch/execute, but check for interrupts
            if (cpuState.getIF() && Devices.getInstance().isIRQPending()
                    && handleInterrupt()) {
                // Leave the halted state only if an interrupt was actually
                // dispatched: hlt waits until the next real interrupt.
                halted = false;
                cpuState.setHalted(false);
            }
            return;
        }

        Instruction instruction = this.fetch();
        instruction.run();

        if (instruction.getMnemonic().equals("hlt")) {
            halted = true;
            cpuState.setHalted(true);
            // RIP already points past hlt — the halted flag prevents
            // re-fetching. Check immediately for pending interrupts.
            if (cpuState.getIF() && Devices.getInstance().isIRQPending()
                    && handleInterrupt()) {
                // Leave the halted state only if an interrupt was actually
                // dispatched: hlt waits until the next real interrupt.
                halted = false;
                cpuState.setHalted(false);
            }
            return;
        }

        // Check for pending hardware interrupts after each instruction
        if (cpuState.getIF() && Devices.getInstance().isIRQPending()) {
            handleInterrupt();
        }
    }

    private Instruction fetch() throws SimulatorException {
        long rip = this.cpuState.getRIP();
        MemoryElement element = this.program.getMemoryElementAt(rip);
        if (!(element instanceof Instruction)) {
            throw new SimulatorException("Cannot execute data at address 0x" + Long.toHexString(rip));
        }
        Instruction instruction = (Instruction) element;
        // This fires PropertyChangeEvent --> RegisterBank updates RIP reactively
        this.cpuState.setRIP(rip + instruction.getSize());

        return instruction;
    }

    /**
     * Handle a pending hardware interrupt via daisy-chain polling.
     * <p>
     * Polls devices in registration order (daisy chain). The first device
     * with INT_REQ set wins. The interrupt entry sequence:
     * push RFLAGS, push RIP, clear IF, jump to IVT handler.
     */
    private boolean handleInterrupt() {
        DeviceMapping winner = Devices.getInstance().pollInterrupt();
        if (winner == null) return false;  // spurious — counter desynchronized

        long rsp = cpuState.getRSP();

        // Clear IF before pushing (pushed FLAGS will have IF=0;
        // iret explicitly re-enables interrupts at the end)
        long savedFlags = cpuState.getFlags();
        cpuState.setIF(false);

        // Push RIP first (return address — goes deeper on stack)
        rsp -= 8;
        writeQwordToMemory(rsp, cpuState.getRIP());

        // Push FLAGS second (goes on top of stack)
        rsp -= 8;
        writeQwordToMemory(rsp, savedFlags);

        cpuState.setRSP(rsp);

        // Jump to handler via IVT (IVN * 8)
        int ivn = winner.getIvn();
        long handlerAddress = readQwordFromMemory(ivn * 8L);
        cpuState.setRIP(handlerAddress);
        return true;
    }

    /**
     * Write a 64-bit value to memory in little-endian byte order.
     */
    private void writeQwordToMemory(long address, long value) {
        for (int i = 0; i < 8; i++) {
            Memory.setValueAt(address + i, (byte) (value >> (i * 8)));
        }
    }

    /**
     * Read a 64-bit value from memory in little-endian byte order.
     */
    private long readQwordFromMemory(long address) {
        long value = 0;
        for (int i = 0; i < 8; i++) {
            value |= ((long) (Memory.getValueAt(address + i) & 0xFF)) << (i * 8);
        }
        return value;
    }

    public static void setRIP(long address) {
        getInstance().cpuState.setRIP(address);
        // Memory selection is now EDT-safe; skip in headless (no GUI) mode
        if(getInstance().cpuView != null) {
            Memory.selectAddress(address);
        }
    }

    public static void updateFlags(long src, long dst, long result, int size, boolean subtract) {
        long mask = 0;
        long msbMask = 0;
        switch(size) {
            case 1:
                mask = 0xFFL;
                msbMask = 1 << 7;
                break;
            case 2:
                mask = 0xFFFFL;
                msbMask = 1 << 15;
                break;
            case 4:
                mask = 0xFFFFFFFFL;
                msbMask = 1L << 31;
                break;
            case 8:
                mask = 0xFFFFFFFFFFFFFFFFL;
                msbMask = 1L << 63;
                break;
        }

        // CF is both a carry and borrow flag
        boolean cf = false;
        if(subtract) {
            if((dst & mask) < (src & mask)) {
                cf = true;
            }
            src *= -1;
        } else {
            BigInteger bSrc = toUnsignedBigInteger(src & mask);
            BigInteger bDst = toUnsignedBigInteger(dst & mask);
            BigInteger bMask = toUnsignedBigInteger(mask);

            cf = bSrc.compareTo(bMask.subtract(bDst)) > 0 || bDst.compareTo(bMask.subtract(bSrc)) > 0;
        }

        boolean zf = (result & mask) == 0;
        boolean sf = (result & msbMask) != 0;
        boolean of = (src & msbMask) == 0 && (dst & msbMask) == 0 && (result & msbMask) != 0
            || (src & msbMask) != 0 && (dst & msbMask) != 0 && (result & msbMask) == 0;
        boolean pf = countSetBits(result & mask) % 2 == 1;

        setCF(cf);
        setZF(zf);
        setSF(sf);
        setOF(of);
        setPF(pf);
    }

    private static BigInteger toUnsignedBigInteger(long i) {
        if(i >= 0L) {
            return BigInteger.valueOf(i);
        } else {
            int upper = (int) (i >>> 32);
            int lower = (int) i;

            return BigInteger.valueOf(Integer.toUnsignedLong(upper))
                .shiftLeft(32)
                .add(BigInteger.valueOf(Integer.toUnsignedLong(lower)));
        }
    }

    private static int countSetBits(long n) {
        int count = 0;
        while(n > 0) {
            count += n & 1;
            n >>= 1;
        }
        return count;
    }


}
