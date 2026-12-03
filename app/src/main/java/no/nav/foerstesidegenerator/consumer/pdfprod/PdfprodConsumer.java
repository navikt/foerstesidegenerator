package no.nav.foerstesidegenerator.consumer.pdfprod;

import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.PostExchange;

public interface PdfprodConsumer {

	@PostExchange(url = "/api/v1/genpdf/pdfprod/foersteside", contentType = "application/json", accept = "application/pdf")
	byte[] genererPdf(@RequestBody PdfprodRequest request);
}
