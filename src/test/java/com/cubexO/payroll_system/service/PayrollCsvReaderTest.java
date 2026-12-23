package com.cubexO.payroll_system.service;

import org.apache.commons.csv.CSVRecord;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.io.StringReader;

import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest
@ActiveProfiles("test")
public class PayrollCsvReaderTest {

    @Test
    void readsCommaInSideQuotedNameAsOneValue() throws Exception {
        String csv = """
                employee_id,name,monthly_salary,working_days,present_days,bonus
                E101,"Rahul, Kumar", 60000,22,20,5000
                """;

        try (PayrollCsvReader reader = new PayrollCsvReader(new StringReader(csv))) {
            reader.validateHeaders(true);
            CSVRecord record = reader.records().iterator().next();
            assertEquals("Rahul, Kumar", reader.getValue(record, "name"));
            assertEquals("E101", reader.getValue(record, "employee_id"));
        }
    }
}
