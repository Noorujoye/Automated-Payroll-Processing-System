package com.noorain.payroll.service.payroll;

import org.junit.jupiter.api.Test;

import com.noorain.payroll.service.payroll.StandardMonthlyPayroll;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StandardMonthlyPayrollTest {

    private final StandardMonthlyPayroll calculator = new StandardMonthlyPayroll();

    @Test
    void calculatesFullMonthPlusBonus() {
        BigDecimal net = calculator.calculateNetSalary(
                new BigDecimal("60000.00"),
                new BigDecimal("22"),
                new BigDecimal("22"),
                new BigDecimal("5000.00"));
        assertEquals(new BigDecimal("65000.00"), net);
    }

    @Test
    void proratesWithHighPrecisionIntermediateDivisionAndRoundsHalfUpToTwoDecimals() {
        // 10000 * 7 / 22 = 3181.8181818182 -> 3181.82
        BigDecimal net = calculator.calculateNetSalary(
                new BigDecimal("10000.00"),
                new BigDecimal("22"),
                new BigDecimal("7"),
                BigDecimal.ZERO);
        assertEquals(new BigDecimal("3181.82"), net);
    }

    @Test
    void returnsBonusOnlyWhenPresentDaysIsZero() {
        BigDecimal net = calculator.calculateNetSalary(
                new BigDecimal("75000.00"),
                new BigDecimal("20"),
                BigDecimal.ZERO,
                new BigDecimal("1500.50"));
        assertEquals(new BigDecimal("1500.50"), net);
    }

    @Test
    void roundsExactHalfCentUpAtFinalScale() {
        // 100.01 * 1 / 2 = 50.005 -> 50.01 under HALF_UP
        BigDecimal net = calculator.calculateNetSalary(
                new BigDecimal("100.01"),
                new BigDecimal("2"),
                new BigDecimal("1"),
                BigDecimal.ZERO);
        assertEquals(new BigDecimal("50.01"), net);
    }
}
