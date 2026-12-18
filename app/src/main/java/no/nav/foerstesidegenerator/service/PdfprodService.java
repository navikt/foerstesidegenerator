package no.nav.foerstesidegenerator.service;

import no.nav.foerstesidegenerator.consumer.pdfprod.PdfprodConsumer;
import no.nav.foerstesidegenerator.consumer.pdfprod.PdfprodRequest;
import no.nav.foerstesidegenerator.exception.FoerstesideGeneratorTechnicalException;
import no.nav.foerstesidegenerator.exception.PdfprodTechnicalException;
import no.nav.foerstesidegenerator.xml.jaxb.gen.BrevdataType;
import no.nav.foerstesidegenerator.xml.jaxb.gen.DokumentType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;

import java.util.List;
import java.util.Locale;

@Service
public class PdfprodService {

	private final PdfprodConsumer pdfprodConsumer;

	public PdfprodService(PdfprodConsumer pdfprodConsumer) {
		this.pdfprodConsumer = pdfprodConsumer;
	}

	public byte[] genererPdfFraPdfprod(BrevdataType brevdataType) {
		var fag = brevdataType.getFag();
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

		try {
			return pdfprodConsumer.genererPdf(request);
		} catch (RestClientResponseException e) {
			int status = e.getStatusCode().value();

			if (e.getStatusCode().is5xxServerError() || status == 408 || status == 429) {
				throw new PdfprodTechnicalException("pdfprod feilet med HTTP-status=" + status, e);
			}
			throw new FoerstesideGeneratorTechnicalException("pdfprod avviste genereringen med HTTP-status=" + status, e);
		} catch (ResourceAccessException e) {
			throw new PdfprodTechnicalException("Forbindelsesfeil eller timeout mot pdfprod", e);
		}
	}

}
