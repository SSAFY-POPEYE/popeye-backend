package com.popeye.backend;

import com.popeye.web.ApiRoutingConfiguration;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.context.annotation.Import;

@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
@Import(ApiRoutingConfiguration.class)
public class PopeyeBackendApplication {

    public static void main(String[] args) {
        SpringApplication.run(PopeyeBackendApplication.class, args);
    }

}
