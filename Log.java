package chat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.logging.ConsoleHandler;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/*
 * =====================================================================================
 *  CLASSE Log  (configuração do java.util.logging)
 * =====================================================================================
 *
 *  PAPEL NO SISTEMA
 *  ----------------
 *  O roteiro proíbe System.out.println() e manda usar java.util.logging.Logger.
 *  Esta classe NÃO escreve logs: ela apenas CONFIGURA o sistema de logging uma vez, no
 *  início do main() do Servidor e do Cliente (Log.configurar()), definindo:
 *     1) o NÍVEL mínimo que será exibido;
 *     2) o FORMATO de cada linha:   27/04/2021 22:50 FINE (apelido) - Mensagem
 *
 *  COMO FUNCIONA O java.util.logging (resumo para a explicação)
 *  ------------------------------------------------------------
 *   - Logger   : o objeto que o código usa para registrar eventos (LOG.info(...), etc.).
 *                Cada classe cria o seu:  Logger.getLogger(NomeDaClasse.class.getName()).
 *   - Level    : a gravidade do evento. Do mais grave ao menos grave:
 *                   SEVERE > WARNING > INFO > CONFIG > FINE > FINER > FINEST
 *                O roteiro exige usar FINE, INFO e "ERROR" (no java.util.logging o nível
 *                de erro se chama SEVERE).
 *                  SEVERE  -> erro (falha de conexão, exceção inesperada)
 *                  WARNING -> algo estranho, mas o programa continua
 *                  INFO    -> marcos importantes (servidor iniciou, fulano entrou)
 *                  FINE    -> detalhes de depuração (mensagem recebida, lista alterada)
 *   - Handler  : para ONDE o log vai (aqui, o console, via ConsoleHandler).
 *   - Formatter: COMO cada linha é escrita (a nossa classe interna "Formato").
 *
 *   Um registro só aparece se passar por DOIS filtros de nível: o do Logger e o do
 *   Handler. Por isso configuramos os dois com o mesmo nível.
 *
 *  O nível é definido por:  java -Dchat.log=INFO -jar Servidor.jar
 *  (se não informar, usa NIVEL_PADRAO). Para a apresentação deixamos FINE, que mostra
 *  tudo; com o código pronto, o roteiro pede para mudar para INFO.
 * =====================================================================================
 */
public final class Log {

    /** Nível usado quando -Dchat.log não é informado na linha de comando. */
    private static final Level NIVEL_PADRAO = Level.FINE;

    /*
     * Construtor privado: é uma classe utilitária (só métodos estáticos), então não faz
     * sentido ninguém instanciá-la com "new Log()".
     */
    private Log() {
    }

    /**
     * Configura o logging. Deve ser chamado UMA vez, no começo do main().
     */
    public static void configurar() {
        // 1) Descobre o nível desejado: propriedade -Dchat.log=... ou o padrão.
        Level nivel = NIVEL_PADRAO;
        String configurado = System.getProperty("chat.log");
        if (configurado != null) {
            try {
                // Level.parse aceita nomes como "FINE", "INFO", "SEVERE" (ignorando
                // maiúsculas/minúsculas porque convertemos com toUpperCase()).
                nivel = Level.parse(configurado.trim().toUpperCase());
            } catch (IllegalArgumentException e) {
                // nível inválido digitado pelo usuário: ignoramos e mantemos o padrão
            }
        }

        // 2) Pega o logger "raiz" (pai de todos os loggers). Configurar a raiz vale para
        //    todos os loggers do programa, pois os filhos herdam dele.
        Logger raiz = Logger.getLogger("");

        // 3) Remove os handlers padrão do Java (que usam o formato feio de duas linhas e
        //    só mostram INFO ou acima) para colocar o nosso no lugar.
        for (Handler h : raiz.getHandlers()) {
            raiz.removeHandler(h);
        }

        // 4) Cria o nosso handler de console (que escreve em System.err) com o nosso
        //    formato e o nível escolhido.
        ConsoleHandler console = new ConsoleHandler();
        console.setLevel(nivel);          // filtro do handler
        console.setFormatter(new Formato());
        raiz.addHandler(console);

        // 5) Filtro do logger raiz (o segundo filtro de nível citado acima).
        raiz.setLevel(nivel);
    }

    /*
     * Formatter: recebe um LogRecord (o "registro" de um evento: nível, mensagem, hora,
     * exceção...) e devolve o texto final da linha.
     *
     * Saída esperada:  dd/MM/yyyy HH:mm NIVEL mensagem
     * Exemplo:         27/04/2021 22:50 FINE (ana) - olá pessoal
     */
    private static class Formato extends java.util.logging.Formatter {

        // DateTimeFormatter é imutável e thread-safe (pode ser compartilhado entre threads,
        // ao contrário do antigo SimpleDateFormat). Isso importa porque várias threads
        // (participantes, fofoqueiro) escrevem log ao mesmo tempo.
        private static final DateTimeFormatter DATA_HORA =
                DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");

        @Override
        public String format(LogRecord r) {
            // Nome do nível: "FINE", "INFO", "WARNING" ou "SEVERE".
            String nivel = r.getLevel().getName();

            // O LogRecord guarda a hora em milissegundos; convertemos para data/hora local.
            LocalDateTime quando = LocalDateTime.ofInstant(
                    Instant.ofEpochMilli(r.getMillis()), ZoneId.systemDefault());

            // Monta a linha: "data hora NIVEL mensagem" + quebra de linha.
            // formatMessage(r) devolve o texto passado ao LOG.xxx("...").
            StringBuilder sb = new StringBuilder();
            sb.append(DATA_HORA.format(quando)).append(' ')
              .append(nivel).append(' ')
              .append(formatMessage(r))
              .append(System.lineSeparator());

            // Se o log veio acompanhado de uma exceção (LOG.log(Level.SEVERE, "msg", e)),
            // anexamos o stack trace. Usamos StringWriter para capturar o texto do
            // stack trace sem imprimir direto no console (nada de System.out/printStackTrace()).
            if (r.getThrown() != null) {
                StringWriter sw = new StringWriter();
                r.getThrown().printStackTrace(new PrintWriter(sw));
                sb.append(sw);
            }
            return sb.toString();
        }
    }
}
