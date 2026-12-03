package br.com.sankhya.acoes;

import br.com.sankhya.extensions.actionbutton.AcaoRotinaJava;
import br.com.sankhya.extensions.actionbutton.ContextoAcao;

/**
 * Botão "Ratear financeiro" (Central de Notas, TGFCAB). Multinota; vale para nota confirmada ou não.
 * Se a nota já estava rateada, desfaz e rateia de novo com os % atuais. Lógica em RateioFinanceiroHelper.
 */
public class RatearFinanceiroBt implements AcaoRotinaJava {

    @Override
    public void doAction(ContextoAcao ctx) throws Exception {
        RateioFinanceiroHelper.executarBotao(ctx, false);
    }
}
