package com.telco.billing;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class TelcoBillingApplication {

    public static void main(String[] args) {
        SpringApplication.run(TelcoBillingApplication.class, args);
    }
}
