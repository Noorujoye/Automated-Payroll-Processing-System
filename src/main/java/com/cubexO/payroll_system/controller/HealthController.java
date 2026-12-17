package com.cubexO.payroll_system.controller;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class HealthController {

    @GetMapping("/")
    public String error() {
        return "error: accessing wrong resource";
    }
}
