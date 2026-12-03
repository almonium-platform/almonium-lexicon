package com.almonium.lexicon;

import java.time.Clock;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;

/**
 * The Almonium dictionary as a service of its own: it holds the entries, the pronunciation clips and the index of
 * spellings, takes what the writers publish, and answers the backends that ask.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class LexiconApp {
    public static void main(String[] args) {
        SpringApplication.run(LexiconApp.class, args);
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
