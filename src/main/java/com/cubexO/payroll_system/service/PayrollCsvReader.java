package com.cubexO.payroll_system.service;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

public class PayrollCsvReader implements AutoCloseable {

    private static final Set<String> REQUIRED_HEADERS = Set.of(
            "employee_id",
            "name",
            "monthly_salary",
            "working_days",
            "present_days",
            "bonus"
    );

    private final CSVParser parser;
    private final Map<String, Integer> headerIndexes;

    public PayrollCsvReader(Path path) throws IOException {
        this(Files.newBufferedReader(path, StandardCharsets.UTF_8));
    }

    public PayrollCsvReader(Reader input) throws IOException {
        Reader bufferedInput = input instanceof BufferedReader
                ? input
                : new BufferedReader(input);

        CSVParser parsedParser = null;

        try {
            CSVFormat format = CSVFormat.DEFAULT.builder()
                    .setHeader()
                    .setSkipHeaderRecord(true)
                    .setTrim(true)
                    .setIgnoreEmptyLines(true)
                    .build();

            parsedParser = format.parse(bufferedInput);

            Map<String, Integer> indexes = new HashMap<>();
            List<String> headers = parsedParser.getHeaderNames();

            for (int index = 0; index < headers.size(); index++) {
                String normalizedHeader = normalizeHeader(headers.get(index));

                if (indexes.putIfAbsent(normalizedHeader, index) != null) {
                    throw new IllegalArgumentException(
                            "Duplicate CSV column: " + normalizedHeader
                    );
                }
            }

            this.parser = parsedParser;
            this.headerIndexes = Map.copyOf(indexes);
        } catch (IOException | RuntimeException exception) {
            if (parsedParser != null) {
                try {
                    parsedParser.close();
                } catch (IOException closeException) {
                    exception.addSuppressed(closeException);
                }
            } else {
                try {
                    bufferedInput.close();
                } catch (IOException closeException) {
                    exception.addSuppressed(closeException);
                }
            }

            throw exception;
        }
    }

    public void validateHeaders(boolean payrollMonthWasProvided) {
        for (String requiredHeader : REQUIRED_HEADERS) {
            if (!headerIndexes.containsKey(requiredHeader)) {
                throw new IllegalArgumentException(
                        "Missing required CSV column: " + requiredHeader
                );
            }
        }

        if (!payrollMonthWasProvided
                && !headerIndexes.containsKey("payroll_month")) {
            throw new IllegalArgumentException(
                    "Provide payroll_month in the request or as a CSV column."
            );
        }
    }

    public String getValue(CSVRecord record, String columnName) {
        Integer index = headerIndexes.get(columnName);

        if (index == null) {
            throw new IllegalArgumentException(
                    "Missing required CSV column: " + columnName
            );
        }

        if (index >= record.size()) {
            throw new IllegalArgumentException(
                    "Missing value for CSV column: " + columnName
            );
        }

        return record.get(index).trim();
    }

    public String getDisplayRow(CSVRecord record) {
        StringWriter output = new StringWriter();

        try (CSVPrinter printer = new CSVPrinter(output, CSVFormat.DEFAULT)) {
            printer.printRecord(record);
            return output.toString().stripTrailing();
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    public boolean isBlankRow(CSVRecord record) {
        return record.toList()
                .stream()
                .allMatch(String::isBlank);
    }

    public Iterable<CSVRecord> records() {
        return parser;
    }

    private String normalizeHeader(String header) {
        return header
                .replace("\uFEFF", "")
                .trim()
                .toLowerCase(Locale.ROOT);
    }

    @Override
    public void close() throws IOException {
        parser.close();
    }

    public boolean hasColumn(String columnName) {
        return headerIndexes.containsKey(columnName);
    }
}