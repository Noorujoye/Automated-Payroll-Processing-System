package com.noorain.payroll.service.payroll;

import org.apache.commons.csv.CSVRecord;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.ActiveProfiles;

import com.noorain.payroll.service.payroll.PayrollCsvReader;

import java.io.StringReader;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
