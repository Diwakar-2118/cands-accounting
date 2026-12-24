package com.fintech.qa.csa.configuration;

import org.springframework.stereotype.Component;

/** The environment (QA, UAT, …) the platform is currently reading from. Null = environment variables / none. */
@Component
public class ActiveEnvironment {
    private volatile String code;
    private volatile String name;

    public String code() {
        return code;
    }

    public String name() {
        return name;
    }

    void set(String code, String name) {
        this.code = code;
        this.name = name;
    }
}
