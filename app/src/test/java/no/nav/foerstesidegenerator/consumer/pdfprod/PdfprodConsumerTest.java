package no.nav.foerstesidegenerator.consumer.pdfprod;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;

import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.http.HttpHeaders.ACCEPT;
import static org.springframework.http.HttpHeaders.CONTENT_TYPE;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE;
import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;
import static org.springframework.http.MediaType.APPLICATION_PDF;
import static org.springframework.http.MediaType.APPLICATION_PDF_VALUE;
import static org.springframework.test.json.JsonCompareMode.STRICT;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class PdfprodConsumerTest {

	private static final String URL = "https://pdfprod.test/api/v1/genpdf/pdfprod/foersteside";
	private static final byte[] PDF = "%PDF-1.7\n%%EOF".getBytes(StandardCharsets.US_ASCII);

	private MockRestServiceServer server;
	private PdfprodConsumer consumer;

	@BeforeEach
	void setUp() {
		var builder = RestClient.builder().baseUrl("https://pdfprod.test");
		server = MockRestServiceServer.bindTo(builder).build();
		consumer = HttpServiceProxyFactory.builderFor(RestClientAdapter.create(builder.build()))
				.build().createClient(PdfprodConsumer.class);
	}

	@AfterEach
	void verifyRequests() {
		server.verify();
	}

	@Test
	void skalSendeJsonOgReturnerePdfBytes() {
		server.expect(requestTo(URL))
				.andExpect(method(POST))
				.andExpect(header(CONTENT_TYPE, APPLICATION_JSON_VALUE))
				.andExpect(header(ACCEPT, APPLICATION_PDF_VALUE))
				.andExpect(content().json("""
						{
						  "spraakkode": "nb",
						  "foerstesidetype": "SKJEMA",
						  "arkivtittel": "Arkivtittel",
						  "overskriftstittel": "Dokumenttittel",
						  "overskrift": "Overskrift",
						  "lopenummer": "20261118052459",
						  "strekkode2": "*2026111805245914008*",
						  "netspostboks": "1400",
						  "bruker": {"brukertype": "ORGANISASJON", "brukerid": "123456789"},
						  "adresse": {
						    "adresselinje1": "Mottaker",
						    "postnummer": "0123",
						    "poststed": "Oslo"
						  },
						  "vedleggsliste": ["Vedlegg"]
						}
						""", STRICT))
				.andRespond(withSuccess(PDF, APPLICATION_PDF));

		assertThat(consumer.genererPdf(request())).isEqualTo(PDF);
	}

	@Test
	void skalUtelateValgfrieFelterSomIkkeErSatt() {
		server.expect(requestTo(URL))
				.andExpect(content().json("""
						{
						  "spraakkode": "nn",
						  "foerstesidetype": "LOESPOST",
						  "overskriftstittel": "Tittel",
						  "overskrift": "Overskrift",
						  "lopenummer": "20261118052459",
						  "strekkode2": "*2026111805245914008*",
						  "netspostboks": "1400",
						  "vedleggsliste": []
						}
						""", STRICT))
				.andRespond(withSuccess(PDF, APPLICATION_PDF));

		consumer.genererPdf(PdfprodRequest.builder()
				.spraakkode("nn")
				.foerstesidetype("LOESPOST")
				.overskriftstittel("Tittel")
				.overskrift("Overskrift")
				.lopenummer("20261118052459")
				.strekkode2("*2026111805245914008*")
				.netspostboks("1400")
				.vedleggsliste(List.of())
				.build());
	}

	@Test
	void skalPropagereKlientfeil() {
		server.expect(requestTo(URL)).andRespond(withStatus(BAD_REQUEST));

		assertThatThrownBy(() -> consumer.genererPdf(request()))
				.isInstanceOf(HttpClientErrorException.BadRequest.class);
	}

	@Test
	void skalSendeDokumentlisteOgUkjentBrukerTilTilpassetMal() {
		server.expect(requestTo(URL))
				.andExpect(content().json("""
						{
						  "spraakkode": "nb",
						  "foerstesidetype": "SKJEMA",
						  "overskriftstittel": "Tittel",
						  "lopenummer": "20261118052459",
						  "strekkode2": "*2026111805245914008*",
						  "netspostboks": "1400",
						  "ukjentBrukerPersoninfo": "Informasjon om ukjent bruker",
						  "dokumentlisteFoersteside": ["Dokument", "Vedlegg"]
						}
						""", STRICT))
				.andRespond(withSuccess(PDF, APPLICATION_PDF));

		consumer.genererPdf(PdfprodRequest.builder()
				.spraakkode("nb")
				.foerstesidetype("SKJEMA")
				.overskriftstittel("Tittel")
				.lopenummer("20261118052459")
				.strekkode2("*2026111805245914008*")
				.netspostboks("1400")
				.ukjentBrukerPersoninfo("Informasjon om ukjent bruker")
				.dokumentlisteFoersteside(List.of("Dokument", "Vedlegg"))
				.build());
	}

	@Test
	void skalPropagereServerfeilUtenRetry() {
		server.expect(requestTo(URL)).andRespond(withStatus(SERVICE_UNAVAILABLE));

		assertThatThrownBy(() -> consumer.genererPdf(request()))
				.isInstanceOf(HttpServerErrorException.ServiceUnavailable.class);
	}

	@Test
	void skalPropagereTimeout() {
		server.expect(requestTo(URL)).andRespond(withException(new SocketTimeoutException("Read timed out")));

		assertThatThrownBy(() -> consumer.genererPdf(request()))
				.isInstanceOf(ResourceAccessException.class)
				.hasCauseInstanceOf(SocketTimeoutException.class);
	}

	private PdfprodRequest request() {
		return PdfprodRequest.builder()
				.spraakkode("nb")
				.foerstesidetype("SKJEMA")
				.arkivtittel("Arkivtittel")
				.overskriftstittel("Dokumenttittel")
				.overskrift("Overskrift")
				.lopenummer("20261118052459")
				.strekkode2("*2026111805245914008*")
				.netspostboks("1400")
				.bruker(new PdfprodRequest.Bruker("ORGANISASJON", "123456789"))
				.adresse(new PdfprodRequest.Adresse("Mottaker", null, null, "0123", "Oslo"))
				.vedleggsliste(List.of("Vedlegg"))
				.build();
	}
}
