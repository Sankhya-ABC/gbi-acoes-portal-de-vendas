package br.com.sankhya.acoes;

import br.com.sankhya.extensions.actionbutton.AcaoRotinaJava;
import br.com.sankhya.extensions.actionbutton.ContextoAcao;

/**
 * Botão "Cancelar rateio" (Central de Notas, TGFCAB). Multinota. Apaga os títulos da empresa 501, devolve o valor
 * cheio ao título da nota e marca AD_PROCESSARRAT = 'N'. Lógica em RateioFinanceiroHelper.
 */
public class CancelarRateioBt implements AcaoRotinaJava {

    @Override
    public void doAction(ContextoAcao ctx) throws Exception {
        RateioFinanceiroHelper.executarBotao(ctx, true);
    }
}
