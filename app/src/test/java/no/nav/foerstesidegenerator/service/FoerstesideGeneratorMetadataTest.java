package no.nav.foerstesidegenerator.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import no.nav.foerstesidegenerator.consumer.dokmet.DokmetService;
import no.nav.foerstesidegenerator.consumer.dokmet.Dokumentproduksjonsinfo;
import no.nav.foerstesidegenerator.consumer.metaforce.MetaforceConsumer;
import no.nav.foerstesidegenerator.consumer.metaforce.support.CreateDocumentResponseTo;
import no.nav.foerstesidegenerator.consumer.pdfprod.PdfprodConsumer;
import no.nav.foerstesidegenerator.domain.Foersteside;
import no.nav.foerstesidegenerator.domain.FoerstesideMapper;
import no.nav.foerstesidegenerator.exception.InvalidRequestException;
import no.nav.foerstesidegenerator.exception.MetaforceTechnicalException;
import no.nav.foerstesidegenerator.repository.FoerstesideRepository;
import no.nav.foerstesidegenerator.service.support.FoerstesideResponseMapper;
import no.nav.foerstesidegenerator.service.support.PostFoerstesideRequestValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;

import java.time.ZonedDateTime;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static no.nav.foerstesidegenerator.TestUtils.createRequestWithAdresse;
import static no.nav.foerstesidegenerator.constants.NavHeaders.NAV_CONSUMER_ID;
import static no.nav.foerstesidegenerator.domain.code.MetadataConstants.PDF_GENERATOR;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FoerstesideGeneratorMetadataTest {

	private static final String LOEPENUMMER = "2026120400001";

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

	private FoerstesideService service;

	@BeforeEach
	void setUp() {
		service = spy(new FoerstesideService(validator, new FoerstesideMapper(), repository,
				new FoerstesideResponseMapper(), dokmet, counter, metaforce, pdfprod,
				new SimpleMeterRegistry()));
	}

	@ParameterizedTest
	@ValueSource(strings = {"forstesidegenerator", "soknadsveiviser", "annen-konsument"})
	void skalRegistrereMetaforceForAlleKonsumenterUtenforTidsvinduet(String consumerId) {
		doReturn(false).when(service).skalBrukePdfprod(eq(consumerId), any(ZonedDateTime.class));
		stubDokmetOgLoepenummer();
		byte[] pdf = "%PDF-1.7\n%%EOF".getBytes(US_ASCII);
		when(metaforce.createDocument(any())).thenReturn(CreateDocumentResponseTo.builder().documentData(pdf).build());

		var response = service.createFoersteside(createRequestWithAdresse(), headers(consumerId));

		assertThat(response.getLoepenummer()).isEqualTo(LOEPENUMMER);
		assertThat(response.getFoersteside()).isEqualTo(pdf).isNotSameAs(pdf);
		var captor = ArgumentCaptor.forClass(Foersteside.class);
		verify(repository, times(2)).save(captor.capture());
		assertThat(captor.getAllValues().getFirst()).isSameAs(captor.getAllValues().getLast());
		Foersteside lagret = captor.getValue();
		assertThat(lagret.getPdfGenerator()).isEqualTo("MetaForce");
		assertThat(lagret.getFoerstesideMetadata().stream().filter(m -> PDF_GENERATOR.equals(m.getKey()))).hasSize(1);
		verify(counter).hentLoepenummer();
		verifyNoInteractions(pdfprod);
	}

	@Test
	void skalIkkeRegistrereGeneratorHvisMetaforceFeiler() {
		stubDokmetOgLoepenummer();
		var feil = new MetaforceTechnicalException("Metaforce feilet", null);
		when(metaforce.createDocument(any())).thenThrow(feil);

		assertThatThrownBy(() -> service.createFoersteside(createRequestWithAdresse(), headers("test"))).isSameAs(feil);

		var captor = ArgumentCaptor.forClass(Foersteside.class);
		verify(repository).save(captor.capture());
		assertThat(captor.getValue().getPdfGenerator()).isNull();
	}

	@Test
	void skalIkkeLagreMetadataVedValideringsfeil() {
		var request = createRequestWithAdresse();
		var headers = headers("test");
		doThrow(new InvalidRequestException("Ugyldig request")).when(validator).validate(request, headers);

		assertThatThrownBy(() -> service.createFoersteside(request, headers)).isInstanceOf(InvalidRequestException.class);

		verifyNoInteractions(repository, counter, dokmet, metaforce);
	}

	private void stubDokmetOgLoepenummer() {
		when(counter.hentLoepenummer()).thenReturn(LOEPENUMMER);
		when(dokmet.hentDokumentproduksjonsinfo()).thenReturn(new Dokumentproduksjonsinfo("mal", "logikk"));
	}

	private HttpHeaders headers(String consumerId) {
		var headers = new HttpHeaders();
		headers.set(NAV_CONSUMER_ID, consumerId);
		return headers;
	}
}
