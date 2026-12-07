package no.nav.foerstesidegenerator.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import no.nav.foerstesidegenerator.api.v1.Adresse;
import no.nav.foerstesidegenerator.api.v1.PostFoerstesideRequest;
import no.nav.foerstesidegenerator.api.v1.code.Foerstesidetype;
import no.nav.foerstesidegenerator.api.v1.code.Spraakkode;
import no.nav.foerstesidegenerator.consumer.dokmet.DokmetService;
import no.nav.foerstesidegenerator.consumer.dokmet.Dokumentproduksjonsinfo;
import no.nav.foerstesidegenerator.consumer.metaforce.MetaforceBrevdataMapper;
import no.nav.foerstesidegenerator.consumer.metaforce.MetaforceConsumer;
import no.nav.foerstesidegenerator.consumer.metaforce.support.CreateDocumentRequestTo;
import no.nav.foerstesidegenerator.consumer.metaforce.support.CreateDocumentResponseTo;
import no.nav.foerstesidegenerator.consumer.pdfprod.PdfprodConsumer;
import no.nav.foerstesidegenerator.consumer.pdfprod.PdfprodRequest;
import no.nav.foerstesidegenerator.domain.Foersteside;
import no.nav.foerstesidegenerator.domain.FoerstesideMapper;
import no.nav.foerstesidegenerator.exception.FoerstesideGeneratorTechnicalException;
import no.nav.foerstesidegenerator.exception.InvalidRequestException;
import no.nav.foerstesidegenerator.exception.MetaforceTechnicalException;
import no.nav.foerstesidegenerator.repository.FoerstesideRepository;
import no.nav.foerstesidegenerator.service.support.FoerstesideResponseMapper;
import no.nav.foerstesidegenerator.service.support.PostFoerstesideRequestValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;
import org.w3c.dom.Element;

import java.net.SocketTimeoutException;
import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static no.nav.foerstesidegenerator.TestUtils.createBaseRequest;
import static no.nav.foerstesidegenerator.constants.NavHeaders.NAV_CONSUMER_ID;
import static no.nav.foerstesidegenerator.domain.code.MetadataConstants.METAFORCE;
import static no.nav.foerstesidegenerator.domain.code.MetadataConstants.PDFPROD;
import static no.nav.foerstesidegenerator.domain.code.MetadataConstants.PDF_GENERATOR;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FoerstesideServiceTest {

	private static final String CONSUMER_ID = "forstesidegenerator";
	private static final String LOEPENUMMER = "2026120400001";
	private static final byte[] PDFPROD_PDF = "%PDF-1.7\npdfprod".getBytes(UTF_8);
	private static final byte[] METAFORCE_PDF = "%PDF-1.7\nmetaforce".getBytes(UTF_8);

	@Mock
	private PostFoerstesideRequestValidator validator;
	@Mock
	private FoerstesideRepository repository;
	@Mock
	private DokmetService dokmet;
	@Mock
	private FoerstesideCounterService counter;
	@Mock
	private MetaforceConsumer metaforce;
	@Mock
	private PdfprodConsumer pdfprod;

	private SimpleMeterRegistry metrics;
	private FoerstesideService service;

	@BeforeEach
	void setUp() {
		metrics = new SimpleMeterRegistry();
		service = spy(new FoerstesideService(validator, new FoerstesideMapper(), repository,
				new FoerstesideResponseMapper(), dokmet, counter, metaforce, pdfprod, metrics));
	}

	@ParameterizedTest
	@CsvSource({
			"2026-12-04T14:59:59.999999999+01:00, MetaForce",
			"2026-12-04T15:00:00+01:00, pdfProd",
			"2026-12-04T15:09:59.999999999+01:00, pdfProd",
			"2026-12-04T15:10:00+01:00, MetaForce",
			"2026-12-03T15:05:00+01:00, MetaForce",
			"2026-12-05T15:05:00+01:00, MetaForce",
			"2026-12-04T14:00:00Z, pdfProd",
			"2026-12-04T15:05:00Z, MetaForce",
			"2026-07-03T13:00:00Z, pdfProd",
			"2026-07-03T13:10:00Z, MetaForce",
			"2026-03-27T14:05:00Z, pdfProd",
			"2026-04-03T13:05:00Z, pdfProd",
			"2026-10-23T13:05:00Z, pdfProd",
			"2026-10-30T14:05:00Z, pdfProd",
			"2026-12-04T13:05:00+01:00, MetaForce"
	})
	void skalBrukeNorskFredagsvindu(String tidspunkt, String forventet) {
		assertThat(service.skalBrukePdfprod(CONSUMER_ID, ZonedDateTime.parse(tidspunkt))).isEqualTo(forventet);
	}

	@Test
	void skalBrukeMetaforceOgRegistrereGeneratorUtenforTidsvinduet() {
		doReturn(METAFORCE).when(service).skalBrukePdfprod(eq(CONSUMER_ID), any(ZonedDateTime.class));
		when(counter.hentLoepenummer()).thenReturn(LOEPENUMMER);
		stubMetaforce();

		var response = service.createFoersteside(createBaseRequest().build(), headers());

		assertThat(response.getFoersteside()).isEqualTo(METAFORCE_PDF);
		assertThat(response.getLoepenummer()).isEqualTo(LOEPENUMMER);
		assertThat(lagretFoersteside().getPdfGenerator()).isEqualTo("MetaForce");
		verifyNoInteractions(pdfprod);
		assertMetrikk("MetaForce", "success");
	}

	@ParameterizedTest
	@MethodSource("spraakOgFoerstesidetyper")
	void skalSendeEksisterendeFlettedataTilPdfprod(Spraakkode spraak, Foerstesidetype type) {
		brukPdfprod();
		when(pdfprod.genererPdf(any())).thenReturn(PDFPROD_PDF);
		var request = createBaseRequest().spraakkode(spraak).foerstesidetype(type).build();

		var response = service.createFoersteside(request, headers());

		assertThat(response.getFoersteside()).isEqualTo(PDFPROD_PDF);
		assertThat(response.getLoepenummer()).isEqualTo(LOEPENUMMER);
		Foersteside lagret = lagretFoersteside();
		assertThat(lagret.getPdfGenerator()).isEqualTo("pdfProd");
		assertThat(lagret.getFoerstesideMetadata().stream().filter(m -> PDF_GENERATOR.equals(m.getKey()))).hasSize(1);

		var captor = ArgumentCaptor.forClass(PdfprodRequest.class);
		verify(pdfprod).genererPdf(captor.capture());
		var sendt = captor.getValue();
		var fag = new MetaforceBrevdataMapper().map(lagret).getFag();
		assertThat(sendt.spraakkode()).isEqualTo(spraak.name().toLowerCase(Locale.ROOT));
		assertThat(sendt.foerstesidetype()).isEqualTo(type.name());
		assertThat(sendt.overskriftstittel()).isEqualTo(fag.getOverskriftstittel());
		assertThat(sendt.overskrift()).isEqualTo(fag.getOverskriftstittel());
		assertThat(sendt.lopenummer()).isEqualTo(fag.getLøpenummer()).hasSize(14);
		assertThat(sendt.strekkode2()).isEqualTo(fag.getStrekkode2());
		assertThat(sendt.netspostboks()).isEqualTo(fag.getNETSPostboks()).isEqualTo("1400");
		assertThat(sendt.bruker().brukerid()).isEqualTo(fag.getBruker().getBrukerID());
		assertThat(sendt.bruker().brukertype()).isEqualTo(fag.getBruker().getBrukertype().value());
		assertThat(sendt.adresse()).isEqualTo(new PdfprodRequest.Adresse(fag.getAdresse().getAdresselinje1(),
				fag.getAdresse().getAdresselinje2(), fag.getAdresse().getAdresselinje3(),
				fag.getAdresse().getPostNr(), fag.getAdresse().getPoststed()));
		assertThat(sendt.dokumentlisteFoersteside()).containsExactlyElementsOf(request.getDokumentlisteFoersteside());
		verifyNoInteractions(dokmet, metaforce);
		verify(service).skalBrukePdfprod(eq(CONSUMER_ID), any(ZonedDateTime.class));
		assertMetrikk("pdfProd", "success");
	}

	@Test
	void skalSendeUkjentBrukerPostboksOgTomDokumentliste() {
		brukPdfprod();
		when(pdfprod.genererPdf(any())).thenReturn(PDFPROD_PDF);
		var request = createBaseRequest().bruker(null).ukjentBrukerPersoninfo("Informasjon om ukjent bruker")
				.adresse(null).netsPostboks("1402").dokumentlisteFoersteside(List.of()).build();

		service.createFoersteside(request, headers());

		var captor = ArgumentCaptor.forClass(PdfprodRequest.class);
		verify(pdfprod).genererPdf(captor.capture());
		assertThat(captor.getValue().bruker()).isNull();
		assertThat(captor.getValue().adresse())
				.isEqualTo(new PdfprodRequest.Adresse("Nav skanning", "Postboks 1402", null, "0109", "Oslo"));
		assertThat(captor.getValue().netspostboks()).isEqualTo("1402");
		assertThat(captor.getValue().ukjentBrukerPersoninfo()).isEqualTo(request.getUkjentBrukerPersoninfo());
		assertThat(captor.getValue().dokumentlisteFoersteside()).isEmpty();
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = {" "})
	void skalSendeStandardadresseNarAdresselinje1Mangler(String adresselinje1) {
		brukPdfprod();
		when(pdfprod.genererPdf(any())).thenReturn(PDFPROD_PDF);
		var request = createBaseRequest()
				.adresse(Adresse.builder().adresselinje1(adresselinje1).postnummer("0123").poststed("Oslo").build())
				.netsPostboks("1402").build();

		service.createFoersteside(request, headers());

		var captor = ArgumentCaptor.forClass(PdfprodRequest.class);
		verify(pdfprod).genererPdf(captor.capture());
		assertThat(captor.getValue().adresse())
				.isEqualTo(new PdfprodRequest.Adresse("Nav skanning", "Postboks 1402", null, "0109", "Oslo"));
	}

	@ParameterizedTest
	@ValueSource(ints = {408, 429, 500, 502, 503, 504})
	void skalBrukeMetaforceSomReserveVedTekniskeHttpFeil(int status) {
		brukPdfprod();
		when(pdfprod.genererPdf(any())).thenThrow(httpFeil(status));
		stubMetaforce();

		var response = service.createFoersteside(createBaseRequest().build(), headers());

		assertThat(response.getFoersteside()).isEqualTo(METAFORCE_PDF);
		assertThat(response.getLoepenummer()).isEqualTo(LOEPENUMMER);
		assertThat(lagretFoersteside(2).getPdfGenerator()).isEqualTo("MetaForce");
		verify(counter).hentLoepenummer();
		var sendtPdfprod = ArgumentCaptor.forClass(PdfprodRequest.class);
		var sendtMetaforce = ArgumentCaptor.forClass(CreateDocumentRequestTo.class);
		verify(pdfprod).genererPdf(sendtPdfprod.capture());
		verify(metaforce).createDocument(sendtMetaforce.capture());
		Element xml = (Element) sendtMetaforce.getValue().getData();
		assertThat(xml.getTextContent()).contains(sendtPdfprod.getValue().lopenummer(), sendtPdfprod.getValue().strekkode2());
		assertThat(metrics.get("foersteside.pdf.fallback").counter().count()).isEqualTo(1);
		assertMetrikk("pdfProd", "error");
		assertMetrikk("MetaForce", "success");
	}

	@Test
	void skalBrukeMetaforceSomReserveVedTimeout() {
		brukPdfprod();
		when(pdfprod.genererPdf(any())).thenThrow(new ResourceAccessException("Timeout", new SocketTimeoutException()));
		stubMetaforce();

		var response = service.createFoersteside(createBaseRequest().build(), headers());

		assertThat(response.getFoersteside()).isEqualTo(METAFORCE_PDF);
		assertThat(lagretFoersteside(2).getPdfGenerator()).isEqualTo("MetaForce");
		assertThat(metrics.get("foersteside.pdf.fallback").counter().count()).isEqualTo(1);
	}

	@ParameterizedTest
	@MethodSource("ugyldigePdfResponser")
	void skalBrukeMetaforceNarPdfprodIkkeReturnererPdf(byte[] ugyldigPdf) {
		brukPdfprod();
		when(pdfprod.genererPdf(any())).thenReturn(ugyldigPdf);
		stubMetaforce();

		var response = service.createFoersteside(createBaseRequest().build(), headers());

		assertThat(response.getFoersteside()).isEqualTo(METAFORCE_PDF);
		assertThat(lagretFoersteside(2).getPdfGenerator()).isEqualTo("MetaForce");
		assertMetrikk("pdfProd", "error");
	}

	@ParameterizedTest
	@ValueSource(ints = {400, 401, 403, 404, 413, 415, 422})
	void skalIkkeSkjuleKontraktsfeilEllerEksponereFeilrespons(int status) {
		brukPdfprod();
		when(pdfprod.genererPdf(any())).thenThrow(httpFeil(status));

		assertThatThrownBy(() -> service.createFoersteside(createBaseRequest().build(), headers()))
				.isExactlyInstanceOf(FoerstesideGeneratorTechnicalException.class)
				.hasMessage("pdfProd avviste genereringen med HTTP-status=" + status)
				.hasNoCause();

		verifyNoInteractions(dokmet, metaforce);
		var captor = ArgumentCaptor.forClass(Foersteside.class);
		verify(repository).save(captor.capture());
		assertThat(captor.getValue().getPdfGenerator()).isEqualTo(PDFPROD);
		assertThat(metrics.find("foersteside.pdf.fallback").counter()).isNull();
		assertMetrikk("pdfProd", "error");
	}

	@Test
	void skalPropagereFeilNarBeggeGeneratorerFeiler() {
		brukPdfprod();
		when(pdfprod.genererPdf(any())).thenThrow(httpFeil(503));
		when(dokmet.hentDokumentproduksjonsinfo()).thenReturn(new Dokumentproduksjonsinfo("mal", "logikk"));
		var feil = new MetaforceTechnicalException("Metaforce feilet", null);
		when(metaforce.createDocument(any())).thenThrow(feil);

		assertThatThrownBy(() -> service.createFoersteside(createBaseRequest().build(), headers())).isSameAs(feil);

		var captor = ArgumentCaptor.forClass(Foersteside.class);
		verify(repository).save(captor.capture());
		assertThat(captor.getValue().getPdfGenerator()).isEqualTo(PDFPROD);
		verify(counter).hentLoepenummer();
		assertMetrikk("pdfProd", "error");
		assertMetrikk("MetaForce", "error");
	}

	@Test
	void skalStoppeForValideringsfeil() {
		PostFoerstesideRequest request = createBaseRequest().build();
		HttpHeaders headers = headers();
		doThrow(new InvalidRequestException("Ugyldig request")).when(validator).validate(request, headers);

		assertThatThrownBy(() -> service.createFoersteside(request, headers)).isInstanceOf(InvalidRequestException.class);

		verifyNoInteractions(counter, repository, dokmet, metaforce, pdfprod);
		verify(service, never()).skalBrukePdfprod(any(), any());
	}

	private void brukPdfprod() {
		when(counter.hentLoepenummer()).thenReturn(LOEPENUMMER);
		doReturn(PDFPROD).when(service).skalBrukePdfprod(eq(CONSUMER_ID), any(ZonedDateTime.class));
	}

	private void stubMetaforce() {
		when(dokmet.hentDokumentproduksjonsinfo()).thenReturn(new Dokumentproduksjonsinfo("mal", "logikk"));
		when(metaforce.createDocument(any())).thenReturn(CreateDocumentResponseTo.builder().documentData(METAFORCE_PDF).build());
	}

	private Foersteside lagretFoersteside() {
		return lagretFoersteside(1);
	}

	private Foersteside lagretFoersteside(int antallLagringer) {
		var captor = ArgumentCaptor.forClass(Foersteside.class);
		verify(repository, times(antallLagringer)).save(captor.capture());
		assertThat(captor.getAllValues()).allSatisfy(foersteside -> assertThat(foersteside).isSameAs(captor.getValue()));
		assertThat(captor.getValue().getFoerstesideMetadata().stream()
				.filter(metadata -> PDF_GENERATOR.equals(metadata.getKey()))).hasSize(1);
		return captor.getValue();
	}

	private void assertMetrikk(String generator, String resultat) {
		assertThat(metrics.get("foersteside.pdf.generering").tags("generator", generator, "resultat", resultat)
				.timer().count()).isEqualTo(1);
	}

	private HttpHeaders headers() {
		var headers = new HttpHeaders();
		headers.set(NAV_CONSUMER_ID, CONSUMER_ID);
		return headers;
	}

	private RestClientResponseException httpFeil(int status) {
		return new RestClientResponseException("Feil med dokumentinnhold", status, "Feil",
				new HttpHeaders(), "Dokumentinnhold som ikke skal logges".getBytes(UTF_8), UTF_8);
	}

	private static Stream<Arguments> spraakOgFoerstesidetyper() {
		return Arrays.stream(Spraakkode.values()).flatMap(spraak ->
				Arrays.stream(Foerstesidetype.values()).map(type -> Arguments.of(spraak, type)));
	}

	private static Stream<Arguments> ugyldigePdfResponser() {
		return Stream.of(Arguments.of((Object) null), Arguments.of(new byte[0]),
				Arguments.of("{}".getBytes(UTF_8)), Arguments.of("<html>Feil</html>".getBytes(UTF_8)),
				Arguments.of("%PDF-".getBytes(UTF_8)));
	}
}
