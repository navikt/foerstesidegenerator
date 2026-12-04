package no.nav.foerstesidegenerator.consumer.pdfprod;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.support.RestClientHttpServiceGroupConfigurer;

import static java.nio.charset.StandardCharsets.UTF_8;

@Slf4j
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "nais.cluster.name", havingValue = "dev-fss")
public class PdfprodRequestLoggingConfig {

	@Bean
	@ConditionalOnProperty(name = "environment", havingValue = "q2")
	RestClientHttpServiceGroupConfigurer pdfprodRequestLoggingConfigurer() {
		// Full requestlogging forutsetter kun syntetiske testdata i q2.
		return groups -> groups.filterByName("pdfprod").forEachClient((group, builder) ->
				builder.requestInterceptor((request, body, execution) -> {
					log.info("pdfProd request JSON: {}", new String(body, UTF_8));
					return execution.execute(request, body);
				}));
	}
}
