package no.nav.foerstesidegenerator.consumer.pdfprod;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Builder;

import java.util.List;

import static com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL;

@Builder
@JsonInclude(NON_NULL)
public record PdfprodRequest(
		String spraakkode,
		String foerstesidetype,
		String arkivtittel,
		String overskriftstittel,
		String overskrift,
		String lopenummer,
		String strekkode2,
		String netspostboks,
		Bruker bruker,
		Adresse adresse,
		List<String> vedleggsliste,
		String ukjentBrukerPersoninfo,
		List<String> dokumentlisteFoersteside) {

	public record Bruker(String brukertype, String brukerid) {
	}

	@JsonInclude(NON_NULL)
	public record Adresse(String adresselinje1, String adresselinje2, String adresselinje3,
						  String postnummer, String poststed) {
	}
}
