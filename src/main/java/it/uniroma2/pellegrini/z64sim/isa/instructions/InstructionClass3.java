/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64sim.isa.instructions;

import it.uniroma2.pellegrini.z64sim.controller.SimulatorController;
import it.uniroma2.pellegrini.z64sim.controller.exceptions.DisassembleException;
import it.uniroma2.pellegrini.z64sim.controller.exceptions.SimulatorException;
import it.uniroma2.pellegrini.z64sim.isa.operands.OperandRegister;


/**
 *
 * @author Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 */
public class InstructionClass3 extends Instruction {

    private static final String[] MNEMONICS = {"sal", "sar", "shr", "rcl", "rcr", "rol", "ror"};

    private final int places;
    private final boolean useCl;
    private final OperandRegister reg;

    public InstructionClass3(String mnemonic, int p, OperandRegister r) {
        super(mnemonic, 3);
        this.places = p;
        this.useCl = false;
        this.reg = r;
        this.setSize(8);
    }

    public InstructionClass3(String mnemonic, OperandRegister r, boolean useCl) {
        super(mnemonic, 3);
        this.places = useCl ? 0 : 1;
        this.useCl = useCl;
        this.reg = r;
        this.setSize(8);
    }

    public int getPlaces() {
        return this.places;
    }

    public boolean isUseCl() {
        return this.useCl;
    }

    public OperandRegister getReg() {
        return this.reg;
    }

    public int getType() {
        if ("shl".equals(this.mnemonic)) {
            return 0;
        }
        return lookupType(MNEMONICS);
    }

    @Override
    protected byte[] encode() {
        byte[] buf = new byte[this.size];
        buf[0] = encodeOpcode(getType());
        if (this.useCl) {
            buf[1] = encodeMode(sizeToSsDs(this.reg.getSize()), sizeToSsDs(this.reg.getSize()), 0, 0);
            buf[2] = encodeSib(0, 0, 0, 0);
            buf[3] = encodeRm(it.uniroma2.pellegrini.z64sim.isa.registers.Register.RCX, this.reg.getRegister());
            writeLE32(buf, 4, 0);
        } else {
            buf[1] = encodeMode(sizeToSsDs(this.reg.getSize()), sizeToSsDs(this.reg.getSize()), 2, 0);
            buf[2] = encodeSib(0, 0, 0, 0);
            buf[3] = encodeRm(0, this.reg.getRegister());
            writeLE32(buf, 4, this.places);
        }
        return buf;
    }

    @Override
    public void run() throws SimulatorException {
        Long value = SimulatorController.getOperandValue(this.reg);

        int shiftCount = this.useCl
                ? (int) (SimulatorController.getCpuState().getRCX() & 0x3FL)
                : this.places;

        if (this.useCl && shiftCount == 0) {
            return;
        }

        int bitWidth = this.reg.getSize() * 8;
        long mask = 0;
        switch(this.reg.getSize()) {
            case 1:
                mask = 0xFFL;
                break;
            case 2:
                mask = 0xFFFFL;
                break;
            case 4:
                mask = 0xFFFFFFFFL;
                break;
            case 8:
                mask = 0xFFFFFFFFFFFFFFFFL;
                break;
        }
        long msbMask = 1L << (bitWidth - 1);
        long msb = value & msbMask;
        long lsb = value & 1;

        long result;

        switch(mnemonic) {
            case "sal":
            case "shl":
                result = (shiftCount >= bitWidth) ? 0L : ((value << shiftCount) & mask);
                SimulatorController.updateFlags(-1, -1, result, this.reg.getSize(), false);
                SimulatorController.setCF(msb != 0);
                if(shiftCount == 1) {
                    SimulatorController.setOF(((result & msbMask) ^ msb) != 0);
                }
                break;
            case "sar": {
                // SAR = Shift Arithmetic Right: preserves sign bit
                long signedVal;
                switch(this.reg.getSize()) {
                    case 1: signedVal = (byte) value.longValue(); break;
                    case 2: signedVal = (short) value.longValue(); break;
                    case 4: signedVal = (int) value.longValue(); break;
                    default: signedVal = value; break;
                }
                int clamped = Math.min(shiftCount, bitWidth - 1);
                result = (signedVal >> clamped) & mask;
                SimulatorController.updateFlags(-1, -1, result, this.reg.getSize(), false);
                SimulatorController.setCF(lsb != 0);
                if(shiftCount == 1) {
                    SimulatorController.setOF(false);
                }
                break;
            }
            case "shr":
                // SHR = Shift Logical Right: fills with zeros
                result = (shiftCount >= bitWidth) ? 0L : (((value & mask) >>> shiftCount) & mask);
                SimulatorController.updateFlags(-1, -1, result, this.reg.getSize(), false);
                SimulatorController.setCF(lsb != 0);
                if(shiftCount == 1) {
                    SimulatorController.setOF(msb != 0);
                }
                break;
            case "rcl": {
                // RCL = Rotate through Carry Left
                result = value;
                boolean cf = SimulatorController.getCF();
                for(int i = 0; i < shiftCount; i++) {
                    boolean oldMsb = (result & msbMask) != 0;
                    result = ((result << 1) & mask) | (cf ? 1 : 0);
                    cf = oldMsb;
                }
                SimulatorController.setCF(cf);
                if(shiftCount == 1) {
                    SimulatorController.setOF(((result & msbMask) != 0) != cf);
                }
                break;
            }
            case "rcr": {
                // RCR = Rotate through Carry Right
                result = value;
                boolean cf = SimulatorController.getCF();
                for(int i = 0; i < shiftCount; i++) {
                    boolean oldLsb = (result & 1) != 0;
                    result = ((result >>> 1) & mask) | (cf ? msbMask : 0);
                    cf = oldLsb;
                }
                SimulatorController.setCF(cf);
                if(shiftCount == 1) {
                    long resultMsb = result & msbMask;
                    long resultMsb1 = result & (msbMask >>> 1);
                    SimulatorController.setOF((resultMsb == 0) == (resultMsb1 != 0));
                }
                break;
            }
            case "rol": {
                // ROL = Rotate Left
                int count = shiftCount % bitWidth;
                result = (count == 0) ? (value & mask) : (((value << count) | ((value & mask) >>> (bitWidth - count))) & mask);
                SimulatorController.setCF((result & 1) != 0);
                if(shiftCount == 1) {
                    SimulatorController.setOF(((result & msbMask) == 0) == ((result & 1) != 0));
                }
                break;
            }
            case "ror": {
                // ROR = Rotate Right
                int count = shiftCount % bitWidth;
                result = (count == 0) ? (value & mask) : ((((value & mask) >>> count) | (value << (bitWidth - count))) & mask);
                SimulatorController.setCF((result & msbMask) != 0);
                if(shiftCount == 1) {
                    long resultMsb = result & msbMask;
                    long resultMsb1 = result & (msbMask >>> 1);
                    SimulatorController.setOF((resultMsb == 0) == (resultMsb1 != 0));
                }
                break;
            }
            default:
                throw new RuntimeException("Unknown Class 3 instruction: " + mnemonic);
        }

        SimulatorController.setOperandValue(this.reg, result);
    }

    @Override
    public String toString() {
        try {
            if (this.useCl) {
                return this.mnemonic + this.reg.getSizeSuffix() + " %cl, " + this.reg;
            }
            return this.mnemonic + this.reg.getSizeSuffix() + " $" + this.places + ", " + this.reg;
        } catch(DisassembleException e) {
            throw new RuntimeException(e);
        }
    }
}
