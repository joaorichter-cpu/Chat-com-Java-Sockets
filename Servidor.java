package chat;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;

/*
 * =====================================================================================
 *  CLASSE Servidor  (main() da aplicação servidor)
 * =====================================================================================
 *
 *  PAPEL NO SISTEMA
 *  ----------------
 *  Centraliza e gerencia todas as conexões. Os clientes NÃO conversam entre si: cada
 *  cliente fala só com o servidor, e o servidor repassa (replica) cada mensagem para
 *  todos os clientes conectados.
 *
 *  AS TRÊS "PEÇAS" DE CONCORRÊNCIA DO SERVIDOR
 *  -------------------------------------------
 *   1) THREAD PRINCIPAL (main): fica num laço aceitando novas conexões (accept()).
 *   2) POOL DE 5 THREADS: cada cliente conectado vira uma tarefa "Participante" que
 *      roda numa thread do pool, lendo as mensagens daquele cliente.
 *   3) FOFOQUEIRO (1 thread só): recebe tarefas "ServicoMensagem" e, uma de cada vez,
 *      envia a mensagem para TODOS os participantes.
 *
 *  FLUXO DE UMA MENSAGEM (para acompanhar na explicação)
 *  -----------------------------------------------------
 *      cliente digita "oi"
 *        -> Participante (thread do pool) lê o objeto Mensagem do socket
 *        -> chama servidor.distribuir(mensagem)
 *        -> cria um ServicoMensagem e o entrega ao fofoqueiro (fila de tarefas)
 *        -> o fofoqueiro (thread única) percorre a lista e escreve a mensagem no
 *           socket de cada participante (inclusive de quem enviou)
 *        -> o Cliente de cada um recebe e mostra na janela.
 * =====================================================================================
 */
public class Servidor {

    /** Porta TCP em que o servidor escuta (exigência do roteiro: 50123). */
    public static final int PORTA = 50123;

    /** Quantidade de threads do pool (exigência do roteiro: 5). */
    private static final int TAMANHO_POOL = 5;

    /*
     * Logger desta classe. É "static final" porque o Logger deve ser mantido por uma
     * referência forte durante toda a execução (senão pode ser coletado pelo GC e perder
     * a configuração).
     */
    private static final Logger LOG = Logger.getLogger(Servidor.class.getName());

    /*
     * LISTA DE PARTICIPANTES (clientes conectados).
     *
     * PROBLEMA DE CONCORRÊNCIA: esta lista é usada por várias threads ao mesmo tempo:
     *   - threads do pool ADICIONAM/REMOVEM participantes (quando alguém entra ou sai);
     *   - o fofoqueiro PERCORRE a lista para enviar cada mensagem.
     * Com um ArrayList comum, se alguém entrasse/saísse enquanto o fofoqueiro percorre a
     * lista, ocorreria ConcurrentModificationException (o que o roteiro manda evitar).
     *
     * SOLUÇÃO: CopyOnWriteArrayList. A cada alteração (add/remove) ela cria uma CÓPIA
     * interna nova do array. Quem está percorrendo continua usando o "retrato" antigo,
     * sem erro e sem precisar travar (synchronized). É ideal aqui porque as LEITURAS
     * (enviar mensagens) são muito mais frequentes que as ESCRITAS (entrar/sair).
     *
     * O tipo declarado é List (interface) e o objeto criado é CopyOnWriteArrayList:
     * programar para a interface deixa o código mais flexível.
     */
    private final List<Participante> participantes = new CopyOnWriteArrayList<>();

    /*
     * POOL DE THREADS DOS PARTICIPANTES: no máximo 5 threads, reaproveitadas.
     * Vantagem do pool: não criamos/destruímos uma thread a cada conexão e limitamos o
     * consumo de recursos.
     * ATENÇÃO (consequência importante): cada Participante ocupa UMA thread do pool
     * durante todo o tempo em que o cliente estiver conectado (fica bloqueado lendo o
     * socket). Logo, só 5 clientes são atendidos simultaneamente; o 6º conecta, mas só
     * é atendido quando alguém sair e liberar uma thread.
     */
    private final ExecutorService pool =
            Executors.newFixedThreadPool(TAMANHO_POOL, nomeado("participante"));

    /*
     * WORKER THREAD "FOFOQUEIRO": um SingleThreadExecutor = exatamente UMA thread com uma
     * fila de tarefas. Todas as mensagens (ServicoMensagem) entram na fila e são
     * executadas UMA POR VEZ, na ordem em que chegaram.
     * Benefícios: (a) a ordem das mensagens é a mesma para todos os clientes;
     *             (b) só uma thread escreve nos sockets dos participantes, evitando que
     *                 duas mensagens se "misturem" no mesmo fluxo.
     */
    private final ExecutorService fofoqueiro =
            Executors.newSingleThreadExecutor(nomeado("fofoqueiro"));

    /*
     * Fábrica de threads só para dar NOMES às threads (participante-1, participante-2...,
     * fofoqueiro-1). Não é obrigatório, mas facilita muito a depuração e a explicação
     * (ex.: num jstack/jcmd Thread.print aparecem esses nomes).
     * AtomicInteger: contador seguro para uso por várias threads sem precisar de lock.
     * "r -> new Thread(...)" é uma expressão lambda que implementa ThreadFactory.
     */
    private static ThreadFactory nomeado(String prefixo) {
        AtomicInteger contador = new AtomicInteger(1);
        return r -> new Thread(r, prefixo + "-" + contador.getAndIncrement());
    }

    /**
     * Laço principal do servidor: aguarda conexões e entrega cada uma ao pool.
     * Roda na thread "main".
     */
    public void iniciar() {
        // try-with-resources: o ServerSocket é fechado automaticamente ao sair do bloco.
        // new ServerSocket(PORTA) "abre a porta" 50123 para receber conexões de clientes.
        try (ServerSocket serverSocket = new ServerSocket(PORTA)) {
            LOG.info("Servidor iniciado, aguardando conexões na porta " + PORTA
                    + " (pool de " + TAMANHO_POOL + " threads)");

            // Laço infinito: o servidor fica de pé até ser encerrado (Ctrl+C) ou ocorrer erro.
            while (true) {
                // accept() BLOQUEIA a thread main até um cliente se conectar; devolve o
                // Socket (o "canal" exclusivo de comunicação com aquele cliente).
                Socket socket = serverSocket.accept();
                LOG.fine("Nova conexão aceita de " + socket.getRemoteSocketAddress());

                // Para cada nova conexão: cria a tarefa Participante e a envia ao pool.
                // execute() devolve na hora; a tarefa roda numa thread do pool (ou espera
                // na fila se as 5 threads estiverem ocupadas). A thread main volta
                // imediatamente ao accept() para aceitar o próximo cliente.
                pool.execute(new Participante(socket, this));
            }
        } catch (IOException e) {
            // Ex.: porta já em uso por outro programa. Nível SEVERE = erro.
            LOG.log(Level.SEVERE, "Erro no servidor", e);
        } finally {
            // Ao sair (por erro), interrompe as threads dos dois executores.
            pool.shutdownNow();
            fofoqueiro.shutdownNow();
            LOG.info("Servidor encerrado");
        }
    }

    /*
     * Os três métodos abaixo são chamados por Participante / ServicoMensagem. Não têm
     * "public": são visíveis apenas dentro do pacote "chat" (encapsulamento).
     */

    /** Registra um participante na lista (chamado pela thread do próprio participante). */
    void adicionar(Participante participante) {
        participantes.add(participante);
        LOG.fine("Participante adicionado. Total conectado: " + participantes.size());
    }

    /**
     * Remove um participante da lista. remove() devolve true só se ele estava na lista,
     * o que evita logar duas vezes caso dois lugares tentem removê-lo ao mesmo tempo.
     */
    void remover(Participante participante) {
        if (participantes.remove(participante)) {
            LOG.fine("Participante removido. Total conectado: " + participantes.size());
        }
    }

    /**
     * Pede ao fofoqueiro que envie a mensagem para todos. Quem chama (Participante) NÃO
     * espera o envio terminar: apenas coloca a tarefa na fila do fofoqueiro e segue
     * lendo o próximo dado do seu cliente.
     */
    void distribuir(Mensagem mensagem) {
        try {
            // Passamos a lista de participantes para o ServicoMensagem poder percorrê-la.
            fofoqueiro.execute(new ServicoMensagem(mensagem, participantes));
        } catch (java.util.concurrent.RejectedExecutionException e) {
            // Acontece se o executor já foi desligado (servidor encerrando).
            LOG.warning("Servidor encerrando; mensagem descartada: " + mensagem);
        }
    }

    /** Ponto de entrada: java -jar Servidor.jar */
    public static void main(String[] args) {
        Log.configurar();          // 1º: configura o logging
        new Servidor().iniciar();  // 2º: cria o servidor e entra no laço de accept()
    }
}
