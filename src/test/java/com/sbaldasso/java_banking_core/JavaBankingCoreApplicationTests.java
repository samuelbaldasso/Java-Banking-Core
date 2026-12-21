package com.sbaldasso.java_banking_core;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

@SpringBootTest
@Import(PostgresTestConfig.class)
class JavaBankingCoreApplicationTests {

	@Test
	void contextLoads() {
	}

}
