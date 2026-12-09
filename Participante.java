package chat;

import java.io.EOFException;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.net.Socket;
import java.net.SocketException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

/*
 * =====================================================================================
 *  CLASSE Participante  (tarefa Runnable, uma por cliente conectado)
 * =====================================================================================
 *
 *  PAPEL NO SISTEMA
 *  ----------------
 *  Representa, DENTRO DO SERVIDOR, um cliente conectado. É a tarefa que "mantém a
 *  comunicação com a aplicação cliente": fica lendo, em laço, as mensagens que o
 *  cliente envia. Ao receber uma, repassa ao fofoqueiro (via Servidor.distribuir).
 *
 *  EM QUAL THREAD RODA?
 *  --------------------
 *  O Servidor cria um Participante por conexão e o submete ao POOL de 5 threads
 *  (pool.execute). O método run() executa numa dessas threads e só termina quando o
 *  cliente sai (##sair##) ou a conexão cai. Enquanto isso, a thread fica ocupada.
 *
 *  OUTRAS THREADS TAMBÉM USAM ESTE OBJETO
 *  --------------------------------------
 *  O método enviar() é chamado pelo FOFOQUEIRO (outra thread) para escrever no socket
 *  deste cliente. Por isso alguns campos são "volatile"/"Atomic" e enviar() é
 *  "synchronized" (veja os comentários em cada um).
 *
 *  CICLO DE VIDA
 *  -------------
 *   1) run(): abre os streams de objetos e se cadastra na lista do Servidor;
 *   2) laço: readObject() -> tratar(mensagem) -> repete;
 *   3) fim (por ##sair##, queda de conexão ou erro): encerrar() remove da lista, fecha
 *      o socket e avisa os demais que a pessoa saiu.
 * =====================================================================================
 */
public class Participante implements Runnable {

    private static final Logger LOG = Logger.getLogger(Participante.class.getName());

    // Canal de comunicação com ESTE cliente e referência ao servidor (para usar a lista
    // de participantes e o fofoqueiro). "final": não mudam depois de criados.
    private final Socket socket;
    private final Servidor servidor;

    /*
     * Garante que o encerramento aconteça UMA única vez, mesmo que mais de uma thread
     * tente encerrar (ex.: a própria thread do participante e o fofoqueiro). O método
     * compareAndSet(false, true) é atômico: só uma thread consegue trocar false->true.
     */
    private final AtomicBoolean encerrado = new AtomicBoolean(false);

    /*
     * Fluxo de SAÍDA (servidor -> cliente). É criado dentro de run() (thread do pool) mas
     * USADO também pelo fofoqueiro (outra thread). "volatile" garante que a outra thread
     * enxergue o valor atualizado (visibilidade entre threads).
     */
    private volatile ObjectOutputStream saida;

    /*
     * Apelido do cliente, preenchido ao receber o comando ENTRAR. Escrito pela thread do
     * participante e lido por outras (nos logs / no encerrar), logo também é "volatile".
     */
    private volatile String apelido;

    /** Chamado pela thread main do Servidor, ao aceitar a conexão. Só guarda as referências. */
    public Participante(Socket socket, Servidor servidor) {
        this.socket = socket;
        this.servidor = servidor;
    }

    /**
     * Corpo da tarefa: executado numa thread do pool durante toda a conexão do cliente.
     */
    @Override
    public void run() {
        LOG.fine("Participante iniciado para " + socket.getRemoteSocketAddress());
        try {
            // ---------------- PASSO 1: abrir os fluxos de OBJETOS ----------------
            // ORDEM IMPORTANTE (evita deadlock): criar PRIMEIRO o ObjectOutputStream e dar
            // flush(). O construtor do ObjectOutputStream escreve um "cabeçalho"; o
            // construtor do ObjectInputStream fica BLOQUEADO esperando ler o cabeçalho do
            // outro lado. Se os dois lados criassem o ObjectInputStream primeiro, ambos
            // ficariam esperando um ao outro para sempre.
            saida = new ObjectOutputStream(socket.getOutputStream());
            saida.flush();
            ObjectInputStream entrada = new ObjectInputStream(socket.getInputStream());

            // ---------------- PASSO 2: entrar na lista do servidor ----------------
            // Só agora (com "saida" já criada) o participante pode receber mensagens do
            // fofoqueiro. Antes disso o fofoqueiro nem o enxerga.
            servidor.adicionar(this);

            // ---------------- PASSO 3: laço de leitura ----------------
            boolean continuar = true;
            while (continuar) {
                // readObject() BLOQUEIA até o cliente enviar um objeto, e devolve o
                // objeto reconstruído (desserializado). O cast converte para Mensagem.
                Mensagem mensagem = (Mensagem) entrada.readObject();
                LOG.fine("Recebido de " + socket.getRemoteSocketAddress() + ": " + mensagem);

                // tratar() devolve false quando o cliente pediu para sair.
                continuar = tratar(mensagem);
            }
        } catch (EOFException | SocketException e) {
            // EOFException: o cliente fechou a conexão sem avisar (fim do fluxo).
            // SocketException: conexão resetada/fechada (inclusive quando NÓS mesmos
            // fechamos o socket, p.ex. quando o fofoqueiro falhou ao enviar).
            // Não é um "erro do programa": apenas registramos em INFO se não foi um
            // encerramento já tratado.
            if (!encerrado.get()) {
                LOG.info("Conexão de " + descricao() + " encerrada sem ##sair## (" + e + ")");
            }
        } catch (IOException | ClassNotFoundException e) {
            // Qualquer outro problema de leitura/desserialização é um erro de verdade.
            LOG.log(Level.SEVERE, "Erro na comunicação com " + descricao(), e);
        } finally {
            // ---------------- PASSO 4: SEMPRE limpar ----------------
            // O finally executa em qualquer cenário (saída normal, exceção, queda). Assim
            // o participante nunca fica "preso" na lista nem com o socket aberto.
            encerrar();
        }
    }

    /**
     * Decide o que fazer com cada mensagem recebida do cliente.
     *
     * @return false quando o participante deve encerrar (cliente pediu para sair).
     */
    private boolean tratar(Mensagem mensagem) {
        // Critério de saída: comando SAIR ou o texto especial "##sair##" (exigência do
        // roteiro). A constante vem de Mensagem para não haver erro de digitação.
        if (mensagem.getComando() == Mensagem.Comando.SAIR
                || Mensagem.TEXTO_SAIR.equals(mensagem.getTexto())) {
            LOG.info(descricao() + " pediu para sair");
            return false; // sai do laço do run()
        }

        if (mensagem.getComando() == Mensagem.Comando.ENTRAR) {
            // Primeira mensagem do cliente: guarda o apelido e avisa a todos que ele entrou.
            apelido = mensagem.getApelido();
            LOG.info(descricao() + " entrou no chat");
            servidor.distribuir(new Mensagem(Mensagem.Comando.ENTRAR, apelido, "entrou no chat"));
        } else {
            // Mensagem de texto comum: repassa ao fofoqueiro, que a replica para todos.
            servidor.distribuir(mensagem);
        }
        return true; // continua no laço
    }

    /**
     * Escreve uma mensagem no socket DESTE cliente. Chamado pelo FOFOQUEIRO.
     *
     * "synchronized": só uma thread por vez pode usar o ObjectOutputStream deste
     * participante. Hoje só o fofoqueiro chama (então já seria seguro), mas o
     * synchronized protege caso outra thread passe a escrever no futuro: dois
     * writeObject() simultâneos corromperiam o fluxo.
     */
    synchronized void enviar(Mensagem mensagem) throws IOException {
        ObjectOutputStream out = saida;
        if (out == null) {
            // Participante recém-criado cujos streams ainda não foram abertos.
            throw new IOException("Fluxo de saída ainda não disponível");
        }
        out.writeObject(mensagem); // serializa o objeto INTEIRO e o coloca no buffer
        out.flush();               // força o envio de verdade pela rede
        // reset(): o ObjectOutputStream guarda referência de TODO objeto já enviado (para
        // reaproveitar caso o mesmo objeto seja enviado de novo). Sem reset() isso vaza
        // memória num chat longo e ainda poderia reenviar dados antigos de objetos
        // alterados. reset() limpa essa memória a cada envio.
        out.reset();
    }

    /**
     * Fecha o socket. Também serve para "destravar" a thread deste participante: ela
     * estará bloqueada em readObject(); ao fechar o socket, o readObject() lança uma
     * exceção e o run() termina normalmente (cai no finally).
     */
    void fechar() {
        try {
            socket.close();
        } catch (IOException e) {
            LOG.log(Level.FINE, "Erro ao fechar socket de " + descricao(), e);
        }
    }

    /**
     * Encerramento ÚNICO e idempotente (pode ser chamado mais de uma vez sem problema).
     */
    private void encerrar() {
        // Só a primeira thread que chegar aqui executa o resto; as demais saem.
        if (!encerrado.compareAndSet(false, true)) {
            return;
        }
        servidor.remover(this); // tira da lista: não receberá mais mensagens
        fechar();               // libera a conexão (socket)

        // Avisa os demais que esta pessoa saiu (só se ela chegou a se identificar).
        // Como o participante já saiu da lista, ele mesmo não recebe este aviso.
        if (apelido != null) {
            servidor.distribuir(new Mensagem(Mensagem.Comando.SAIR, apelido, "saiu do chat"));
        }
        LOG.fine("Participante finalizado: " + descricao());
        // Ao retornar de run(), a thread do pool fica livre para atender outro cliente.
    }

    /** Texto "apelido@ip:porta" usado nos logs. Antes do ENTRAR o apelido aparece como "?". */
    private String descricao() {
        return (apelido != null ? apelido : "?") + "@" + socket.getRemoteSocketAddress();
    }

    /** toString usado ao imprimir o participante em logs (ex.: no WARNING do fofoqueiro). */
    @Override
    public String toString() {
        return descricao();
    }
}
