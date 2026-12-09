package no.nav.foerstesidegenerator.service;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.extern.slf4j.Slf4j;
import no.nav.foerstesidegenerator.api.v1.FoerstesideResponse;
import no.nav.foerstesidegenerator.api.v1.PostFoerstesideRequest;
import no.nav.foerstesidegenerator.api.v1.PostFoerstesideResponse;
import no.nav.foerstesidegenerator.consumer.dokmet.DokmetService;
import no.nav.foerstesidegenerator.consumer.dokmet.Dokumentproduksjonsinfo;
import no.nav.foerstesidegenerator.consumer.metaforce.MetaforceBrevdataMapper;
import no.nav.foerstesidegenerator.consumer.metaforce.MetaforceConsumer;
import no.nav.foerstesidegenerator.consumer.metaforce.support.CreateDocumentRequestTo;
import no.nav.foerstesidegenerator.consumer.metaforce.support.XMLTransformer;
import no.nav.foerstesidegenerator.consumer.pdfprod.PdfprodConsumer;
import no.nav.foerstesidegenerator.consumer.pdfprod.PdfprodRequest;
import no.nav.foerstesidegenerator.domain.Foersteside;
import no.nav.foerstesidegenerator.domain.FoerstesideMapper;
import no.nav.foerstesidegenerator.domain.FoerstesideMetadata;
import no.nav.foerstesidegenerator.exception.FoerstesideGeneratorTechnicalException;
import no.nav.foerstesidegenerator.exception.FoerstesideNotFoundException;
import no.nav.foerstesidegenerator.exception.InvalidLoepenummerException;
import no.nav.foerstesidegenerator.exception.PdfprodTechnicalException;
import no.nav.foerstesidegenerator.repository.FoerstesideRepository;
import no.nav.foerstesidegenerator.service.support.FoerstesideResponseMapper;
import no.nav.foerstesidegenerator.service.support.PostFoerstesideRequestValidator;
import no.nav.foerstesidegenerator.xml.jaxb.gen.BrevdataType;
import no.nav.foerstesidegenerator.xml.jaxb.gen.DokumentType;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Locale;

import static java.lang.String.format;
import static java.time.DayOfWeek.WEDNESDAY;
import static no.nav.foerstesidegenerator.constants.NavHeaders.NAV_CONSUMER_ID;
import static no.nav.foerstesidegenerator.domain.code.MetadataConstants.PDF_GENERATOR;
import static no.nav.foerstesidegenerator.service.support.LuhnCheckDigitHelper.validateLoepenummerWithCheckDigit;
import static no.nav.foerstesidegenerator.util.SafeLoggingUtil.removeUnsafeChars;

@Slf4j
@Service
public class FoerstesideService {

	private static final int LOEPENUMMER_LENGTH = 13;
	private static final int LOEPENUMMER_LENGTH_WITH_CHECK_DIGIT = 14;
	private static final ZoneId OSLO = ZoneId.of("Europe/Oslo");
	private static final String METAFORCE = "MetaForce";
	private static final String PDFPROD = "pdfProd";

	private final PostFoerstesideRequestValidator postFoerstesideRequestValidator;
	private final FoerstesideMapper foerstesideMapper;
	private final FoerstesideRepository foerstesideRepository;
	private final FoerstesideResponseMapper foerstesideResponseMapper;
	private final DokmetService dokmetService;
	private final MetaforceConsumer metaforceConsumer;
	private final MetaforceBrevdataMapper metaforceBrevdataMapper;
	private final FoerstesideCounterService foerstesideCounterService;
	private final PdfprodConsumer pdfprodConsumer;
	private final MeterRegistry meterRegistry;

	public FoerstesideService(final PostFoerstesideRequestValidator postFoerstesideRequestValidator,
							  final FoerstesideMapper foerstesideMapper,
							  final FoerstesideRepository foerstesideRepository,
							  final FoerstesideResponseMapper foerstesideResponseMapper,
							  DokmetService dokmetService,
							  final FoerstesideCounterService foerstesideCounterService,
							  final MetaforceConsumer metaforceConsumer,
							  final PdfprodConsumer pdfprodConsumer,
							  final MeterRegistry meterRegistry) {
		this.postFoerstesideRequestValidator = postFoerstesideRequestValidator;
		this.foerstesideMapper = foerstesideMapper;
		this.foerstesideRepository = foerstesideRepository;
		this.foerstesideResponseMapper = foerstesideResponseMapper;
		this.dokmetService = dokmetService;
		this.metaforceConsumer = metaforceConsumer;
		this.foerstesideCounterService = foerstesideCounterService;
		this.metaforceBrevdataMapper = new MetaforceBrevdataMapper();
		this.pdfprodConsumer = pdfprodConsumer;
		this.meterRegistry = meterRegistry;
	}

	public PostFoerstesideResponse createFoersteside(PostFoerstesideRequest request, HttpHeaders headers) {
		ZonedDateTime mottatt = ZonedDateTime.now(OSLO);
		postFoerstesideRequestValidator.validate(request, headers);

		Foersteside foersteside = incrementLoepenummerAndPersist(request, headers);
		BrevdataType brevdata = metaforceBrevdataMapper.map(foersteside);
		byte[] pdf;
		String pdfGenerator;
		if (skalBrukePdfprod(headers.getFirst(NAV_CONSUMER_ID), mottatt)) {
			try {
				pdf = genererPdfFraPdfprod(brevdata);
				pdfGenerator = PDFPROD;
			} catch (PdfprodTechnicalException e) {
				log.warn("pdfProd feilet teknisk. Forsøker MetaForce med samme løpenummer. Årsak={}", e.getMessage());
				meterRegistry.counter("foersteside.pdf.fallback").increment();
				pdf = genererPdfFraMetaforce(brevdata);
				pdfGenerator = METAFORCE;
			}
		} else {
			pdf = genererPdfFraMetaforce(brevdata);
			pdfGenerator = METAFORCE;
		}
		foersteside.addFoerstesideMetadata(new FoerstesideMetadata(foersteside, PDF_GENERATOR, pdfGenerator));
		foerstesideRepository.save(foersteside);

		log.info("Ny førsteside med løpenummer={} har blitt generert med pdfGenerator={}",
				foersteside.getLoepenummer(), pdfGenerator);
		return PostFoerstesideResponse.builder()
				.foersteside(pdf.clone())
				.loepenummer(foersteside.getLoepenummer())
				.build();
	}

	boolean skalBrukePdfprod(String consumerId, ZonedDateTime mottatt) {
		if (!("forstesidegenerator".equals(consumerId) || "forstesidegenerator-q2".equals(consumerId))) {
			return false;
		}
		ZonedDateTime norskTid = mottatt.withZoneSameInstant(OSLO);
		LocalTime klokkeslett = norskTid.toLocalTime();
		return norskTid.getDayOfWeek() == WEDNESDAY
				&& !klokkeslett.isBefore(LocalTime.of(10, 0))
				&& klokkeslett.isBefore(LocalTime.of(11, 0));
	}

	private Foersteside incrementLoepenummerAndPersist(PostFoerstesideRequest request, HttpHeaders headers) {
		String loepenummer = foerstesideCounterService.hentLoepenummer();
		Foersteside foersteside = foerstesideMapper.map(request, loepenummer, headers);
		foerstesideRepository.save(foersteside);
		return foersteside;
	}

	private byte[] genererPdfFraMetaforce(BrevdataType brevdata) {
		Timer.Sample timer = Timer.start(meterRegistry);
		String resultat = "error";
		try {
			Dokumentproduksjonsinfo dokumentproduksjonsinfo = dokmetService.hentDokumentproduksjonsinfo();
			CreateDocumentRequestTo metaforceRequest = new CreateDocumentRequestTo(
					dokumentproduksjonsinfo.malLogikkFil(),
					dokumentproduksjonsinfo.ikkeRedigerbarMalId(),
					XMLTransformer.transformXML(brevdata));
			byte[] pdf = metaforceConsumer.createDocument(metaforceRequest).getDocumentData();
			resultat = "success";
			return pdf;
		} finally {
			timer.stop(meterRegistry.timer("foersteside.pdf.generering",
					"generator", METAFORCE, "resultat", resultat));
		}
	}

	private byte[] genererPdfFraPdfprod(BrevdataType brevdata) {
		var fag = brevdata.getFag();
		var bruker = fag.getBruker();
		var adresse = fag.getAdresse();
		var request = PdfprodRequest.builder()
				.spraakkode(fag.getSpraakkode().value().toLowerCase(Locale.ROOT))
				.foerstesidetype(fag.getFoerstesideType().value())
				.overskriftstittel(fag.getOverskriftstittel())
				.overskrift(fag.getOverskriftstittel())
				.lopenummer(fag.getLøpenummer())
				.strekkode2(fag.getStrekkode2())
				.netspostboks(fag.getNETSPostboks())
				.bruker(bruker == null ? null : new PdfprodRequest.Bruker(bruker.getBrukertype().value(), bruker.getBrukerID()))
				.adresse(adresse == null
						? new PdfprodRequest.Adresse("Nav skanning", "Postboks " + fag.getNETSPostboks(), null, "0109", "Oslo")
						: new PdfprodRequest.Adresse(adresse.getAdresselinje1(),
						adresse.getAdresselinje2(), adresse.getAdresselinje3(), adresse.getPostNr(), adresse.getPoststed()))
				.ukjentBrukerPersoninfo(fag.getUkjentBrukerPersoninfo())
				.dokumentlisteFoersteside(fag.getDokumentListe() == null ? List.of()
						: fag.getDokumentListe().getDokument().stream().map(DokumentType::getDokumentTittel).toList())
				.build();
		Timer.Sample timer = Timer.start(meterRegistry);
		String resultat = "error";
		try {
			byte[] pdf = pdfprodConsumer.genererPdf(request);
			if (pdf == null || pdf.length < 8 || pdf[0] != '%' || pdf[1] != 'P'
					|| pdf[2] != 'D' || pdf[3] != 'F' || pdf[4] != '-') {
				throw new PdfprodTechnicalException("pdfProd returnerte ikke en PDF");
			}
			resultat = "success";
			return pdf;
		} catch (RestClientResponseException e) {
			int status = e.getStatusCode().value();
			// Feilresponsen kan inneholde dokumentinnhold og skal ikke logges eller returneres.
			if (e.getStatusCode().is5xxServerError() || status == 408 || status == 429) {
				throw new PdfprodTechnicalException("pdfProd feilet med HTTP-status=" + status);
			}
			throw new FoerstesideGeneratorTechnicalException("pdfProd avviste genereringen med HTTP-status=" + status, null);
		} catch (ResourceAccessException e) {
			throw new PdfprodTechnicalException("Forbindelsesfeil eller timeout mot pdfProd");
		} finally {
			timer.stop(meterRegistry.timer("foersteside.pdf.generering",
					"generator", PDFPROD, "resultat", resultat));
		}
	}

	public FoerstesideResponse getFoersteside(String loepenummer) {
		validerLoepenummer(loepenummer);
		Foersteside domain = foerstesideRepository.findByLoepenummer(loepenummer.substring(0, LOEPENUMMER_LENGTH))
				.orElseThrow(() -> new FoerstesideNotFoundException(format("Kan ikke finne foersteside med loepenummer=%s", loepenummer)));
		FoerstesideResponse response = foerstesideResponseMapper.map(domain);
		domain.incrementUthenting();
		domain.setDatoUthentet(LocalDateTime.now());

		return response;
	}

	private void validerLoepenummer(String loepenummer) {
		if (!loepenummer.matches("[0-9]+")) {
			log.warn("Løpenummer inneholder ugyldige tegn. Løpenummeret kan kun bestå av siffer. Filtrert løpenummer={}", removeUnsafeChars(loepenummer));
			throw new InvalidLoepenummerException("Løpenummer inneholder ugyldige tegn");
		} else if (loepenummer.length() < LOEPENUMMER_LENGTH || loepenummer.length() > LOEPENUMMER_LENGTH_WITH_CHECK_DIGIT) {
			log.warn("Løpenummer har ugyldig lengde. løpenummer={}", loepenummer);
			throw new InvalidLoepenummerException("Løpenummer har ugyldig lengde");
		} else if (loepenummer.length() == LOEPENUMMER_LENGTH_WITH_CHECK_DIGIT && !validateLoepenummerWithCheckDigit(loepenummer)) {
			log.warn("Kontrollsiffer oppgitt er feil løpenummer={}", loepenummer);
			throw new InvalidLoepenummerException("Kontrollsiffer oppgitt er feil løpenummer=" + loepenummer);
		}
	}
}
