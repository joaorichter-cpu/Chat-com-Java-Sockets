package chat;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GridBagLayout;
import java.awt.event.ActionEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.EOFException;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;

/*
 * =====================================================================================
 *  CLASSE Cliente  (main() da aplicação cliente + janela Swing)
 * =====================================================================================
 *
 *  USO:  java -jar Cliente.jar <ip-do-servidor> <apelido>
 *
 *  PAPEL NO SISTEMA
 *  ----------------
 *  É a aplicação que o usuário enxerga: uma janela com
 *     - uma área grande (só leitura) que mostra as mensagens vindas do servidor;
 *     - um campo de texto para digitar e um botão "Enviar".
 *  O cliente NÃO exibe a mensagem que digitou diretamente: ele a envia ao servidor, e o
 *  servidor a devolve para todos (inclusive para o remetente). Só então ela aparece
 *  (por isso a janela mostra "apenas mensagens recebidas do servidor", como na Figura 1).
 *
 *  AS THREADS DO CLIENTE (ponto central da explicação)
 *  ---------------------------------------------------
 *   1) THREAD MAIN: valida os argumentos, conecta ao servidor e dispara a criação da
 *      janela. Depois termina (a aplicação continua viva pelas outras threads).
 *   2) EDT (Event Dispatch Thread): a ÚNICA thread autorizada a mexer nos componentes
 *      Swing (criar janela, escrever no JTextArea, tratar cliques/teclas). Se ela ficar
 *      bloqueada (ex.: esperando a rede), a janela "congela".
 *   3) THREAD "leitor-servidor": fica bloqueada em readObject() esperando mensagens do
 *      servidor. Ao chegar uma, pede à EDT (invokeLater) para mostrá-la na tela.
 *   4) THREAD DO EXECUTOR "envio" (SingleThreadExecutor): faz as ESCRITAS de rede, para a
 *      EDT nunca esperar pela rede.
 *
 *  REGRA DE OURO: rede nunca na EDT; tela nunca fora da EDT.
 * =====================================================================================
 */
public class Cliente extends JFrame {

    // JFrame é Serializable, então o compilador pede este número (não tem uso prático aqui).
    private static final long serialVersionUID = 1L;

    private static final Logger LOG = Logger.getLogger(Cliente.class.getName());

    /*
     * Porta do servidor. Repetida aqui (e não lida de Servidor.PORTA) de propósito: o
     * Cliente.jar não contém a classe Servidor, então o Cliente não pode depender dela.
     */
    private static final int PORTA = 50123;

    /** Tempo máximo para conseguir conectar (evita ficar travado se o IP não responder). */
    private static final int TIMEOUT_CONEXAO_MS = 5000;

    /** Formato da hora exibida na janela: 27/04/2021 22:50 */
    private static final DateTimeFormatter DATA_HORA = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");

    // ------------------------- dados da conexão -------------------------
    private final String apelido;                  // nome deste usuário no chat
    // "transient" só para silenciar o aviso do compilador (JFrame é Serializable e estes
    // campos não são serializáveis). Não tem efeito prático, pois a janela nunca é serializada.
    private final transient Socket socket;         // canal com o servidor
    private final transient ObjectOutputStream saida; // fluxo para ENVIAR objetos ao servidor

    // ------------------------- componentes da janela -------------------------
    private final JTextArea areaMensagens = new JTextArea(); // mostra as mensagens recebidas
    private final JTextArea campoTexto = new JTextArea();    // onde o usuário digita
    private final JButton botaoEnviar = new JButton("Enviar");

    /*
     * Executor com UMA thread dedicada a ENVIAR dados pela rede. Motivos:
     *  - a EDT (interface) nunca fica bloqueada esperando a rede;
     *  - como é uma thread só, as mensagens saem na ordem em que o usuário as enviou e
     *    nunca duas threads escrevem ao mesmo tempo no ObjectOutputStream.
     */
    private final transient ExecutorService envio = Executors.newSingleThreadExecutor();

    /*
     * Indica "o usuário já fechou a janela, estamos encerrando". Serve para:
     *  - não tratar como ERRO a exceção que aparece na leitura quando fechamos o socket;
     *  - impedir que sair() execute duas vezes.
     * AtomicBoolean: acessado por várias threads (EDT, executor e leitor).
     */
    private final AtomicBoolean encerrando = new AtomicBoolean(false);

    /*
     * Trava de contagem (latch) com valor 1. A thread de leitura faz countDown() ao
     * terminar (isto é, quando o servidor fechou a conexão). Quem estiver em await() é
     * liberado. Usamos no encerramento: o cliente espera o servidor confirmar a saída.
     */
    private final CountDownLatch leituraEncerrada = new CountDownLatch(1);

    /**
     * Construtor: roda na EDT (chamado dentro de SwingUtilities.invokeLater no main).
     *
     * @param apelido nome do usuário
     * @param socket  conexão JÁ estabelecida com o servidor
     */
    public Cliente(String apelido, Socket socket) throws IOException {
        super("Chat - " + apelido); // título da janela
        this.apelido = apelido;
        this.socket = socket;

        // Abre o fluxo de SAÍDA primeiro e dá flush (mesma razão do Participante: evitar
        // deadlock no "aperto de mão" dos streams de objetos). O fluxo de ENTRADA é aberto
        // pela thread leitora (método receber), porque seu construtor pode bloquear
        // esperando o servidor, e a EDT não pode ficar bloqueada.
        this.saida = new ObjectOutputStream(socket.getOutputStream());
        this.saida.flush();

        montarJanela(); // cria os componentes e define os comportamentos

        // Inicia a thread que fica recebendo mensagens do servidor.
        // "this::receber" é uma referência de método: executa o método receber() na nova thread.
        Thread leitor = new Thread(this::receber, "leitor-servidor");
        // Daemon = thread "de serviço": não impede a JVM de encerrar quando a janela fechar.
        leitor.setDaemon(true);
        leitor.start();

        // Primeira mensagem ao servidor: apresenta-se com o comando ENTRAR e o apelido.
        enviarAsync(new Mensagem(Mensagem.Comando.ENTRAR, apelido, ""));
    }

    // =====================================================================
    //  MONTAGEM DA JANELA (layout igual ao da Figura 1 do roteiro)
    // =====================================================================
    private void montarJanela() {
        // Área de mensagens: somente leitura, com quebra de linha automática (por palavra)
        // e fonte monoespaçada (letras com a mesma largura, como na figura).
        areaMensagens.setEditable(false);
        areaMensagens.setLineWrap(true);
        areaMensagens.setWrapStyleWord(true);
        areaMensagens.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        areaMensagens.setMargin(new java.awt.Insets(4, 4, 4, 4)); // respiro interno

        // Campo de digitação também quebra linha automaticamente.
        campoTexto.setLineWrap(true);
        campoTexto.setWrapStyleWord(true);

        // JScrollPane adiciona barras de rolagem quando o conteúdo ultrapassa o tamanho.
        JScrollPane painelMensagens = new JScrollPane(areaMensagens);
        painelMensagens.setBorder(BorderFactory.createEmptyBorder(8, 8, 0, 8));

        JScrollPane painelEntrada = new JScrollPane(campoTexto);
        painelEntrada.setPreferredSize(new Dimension(0, 70)); // altura do campo de digitação

        // Painel com GridBagLayout apenas para CENTRALIZAR o botão verticalmente
        // (sem isso o botão esticaria até a altura do campo de texto).
        JPanel painelBotao = new JPanel(new GridBagLayout());
        painelBotao.add(botaoEnviar);

        // Parte de baixo: campo de texto ocupa o centro e o botão fica à direita (EAST).
        JPanel inferior = new JPanel(new BorderLayout(8, 0));
        inferior.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        inferior.add(painelEntrada, BorderLayout.CENTER);
        inferior.add(painelBotao, BorderLayout.EAST);

        // A janela (JFrame) usa BorderLayout: mensagens no centro (ocupando o espaço
        // que sobra) e o painel de digitação embaixo (SOUTH).
        getContentPane().add(painelMensagens, BorderLayout.CENTER);
        getContentPane().add(inferior, BorderLayout.SOUTH);

        // ---------- Eventos ----------

        // Clique no botão -> envia o texto. (e -> enviarTexto() é uma lambda de ActionListener.)
        botaoEnviar.addActionListener(e -> enviarTexto());

        // Tecla ENTER no campo de texto também envia (Shift+Enter continua quebrando linha).
        // O Swing usa dois mapas: InputMap (tecla -> nome da ação) e ActionMap (nome -> ação).
        // Trocamos a ação padrão do ENTER (inserir quebra de linha) pela nossa.
        campoTexto.getInputMap().put(KeyStroke.getKeyStroke("ENTER"), "enviar");
        campoTexto.getActionMap().put("enviar", new AbstractAction() {
            private static final long serialVersionUID = 1L;

            @Override
            public void actionPerformed(ActionEvent e) {
                enviarTexto();
            }
        });

        // FECHAR A JANELA: normalmente o Swing destruiria a janela na hora. Com
        // DO_NOTHING_ON_CLOSE nós assumimos o controle, para poder primeiro avisar o
        // servidor (enviar "##sair##") e só depois fechar. O listener abaixo é chamado
        // quando o usuário clica no "X".
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                sair();
            }
        });

        setSize(420, 340);           // tamanho da janela
        setLocationRelativeTo(null); // centraliza na tela
    }

    // =====================================================================
    //  ENVIO (cliente -> servidor)
    // =====================================================================

    /**
     * Chamado na EDT (clique ou ENTER). Lê o texto digitado, limpa o campo e envia.
     */
    private void enviarTexto() {
        String texto = campoTexto.getText().trim(); // trim() remove espaços/quebras nas pontas
        // Ignora mensagem vazia ou envio depois de o usuário já ter mandado fechar.
        if (texto.isEmpty() || encerrando.get()) {
            return;
        }
        campoTexto.setText(""); // limpa o campo de digitação
        enviarAsync(new Mensagem(Mensagem.Comando.TEXTO, apelido, texto));
    }

    /**
     * Entrega o envio à thread do executor "envio" e retorna na hora, sem esperar a rede.
     * (Assim a janela nunca trava mesmo que a rede esteja lenta.)
     */
    private void enviarAsync(Mensagem mensagem) {
        envio.execute(() -> {
            try {
                escrever(mensagem);
            } catch (IOException e) {
                LOG.log(Level.SEVERE, "Falha ao enviar " + mensagem, e);
            }
        });
    }

    /**
     * Escrita efetiva no socket. Só deve ser chamada pela thread do executor "envio".
     */
    private void escrever(Mensagem mensagem) throws IOException {
        saida.writeObject(mensagem); // serializa o objeto Mensagem INTEIRO
        saida.flush();               // empurra os bytes para a rede
        saida.reset();               // evita acumular referências no stream (ver Participante.enviar)
        LOG.fine("Enviado: " + mensagem);
    }

    /**
     * Encerramento ao fechar a janela (chamado na EDT pelo WindowListener).
     *
     * Sequência:
     *   1) marca "encerrando" (garante que só executa uma vez);
     *   2) na thread "envio": manda "##sair##", avisa que não enviará mais nada
     *      (shutdownOutput) e ESPERA até 2 s o servidor fechar a conexão do lado dele;
     *   3) em qualquer caso fecha o socket;
     *   4) fecha a janela (dispose). Sem threads não-daemon vivas, a JVM encerra sozinha.
     *
     * Por que esperar o servidor? Se fechássemos o socket imediatamente após o envio,
     * poderia haver reset da conexão e o servidor perceberia uma "queda" em vez de ler o
     * "##sair##". Esperando, o servidor sempre recebe o pedido de saída e sua thread
     * Participante termina normalmente.
     */
    private void sair() {
        // compareAndSet(false, true): só a primeira chamada passa; as demais retornam.
        if (!encerrando.compareAndSet(false, true)) {
            return;
        }
        LOG.info("Encerrando cliente de " + apelido);
        envio.execute(() -> {
            try {
                escrever(new Mensagem(Mensagem.Comando.SAIR, apelido, Mensagem.TEXTO_SAIR));
                socket.shutdownOutput(); // "não vou mais enviar nada" (o servidor lê fim de fluxo)
                // await: espera a thread leitora terminar (o servidor fechou a conexão).
                // Devolve false se estourar os 2 segundos.
                if (!leituraEncerrada.await(2, TimeUnit.SECONDS)) {
                    LOG.warning("Servidor não confirmou o encerramento; fechando mesmo assim");
                }
            } catch (IOException e) {
                LOG.log(Level.WARNING, "Não foi possível avisar o servidor da saída", e);
            } catch (InterruptedException e) {
                // Boa prática: restaurar o "sinal" de interrupção da thread.
                Thread.currentThread().interrupt();
            } finally {
                // finally: o socket é fechado aconteça o que acontecer.
                try {
                    socket.close();
                } catch (IOException e) {
                    LOG.log(Level.FINE, "Erro ao fechar socket", e);
                }
                LOG.fine("Conexão do cliente fechada");
            }
        });
        envio.shutdown(); // não aceita novas tarefas; termina a thread depois da tarefa acima
        dispose();        // fecha a janela (a JVM encerra quando não restarem threads ativas)
    }

    // =====================================================================
    //  RECEPÇÃO (servidor -> cliente)
    // =====================================================================

    /**
     * Corpo da thread "leitor-servidor". Fica em laço lendo mensagens do servidor.
     * Esta thread NÃO mexe na tela diretamente: delega para a EDT via exibir().
     */
    private void receber() {
        // try-with-resources: ao terminar, o ObjectInputStream (e portanto o socket) é fechado.
        // O construtor do ObjectInputStream pode demorar: ele espera o cabeçalho enviado
        // pelo servidor. Se o servidor estiver com as 5 vagas do pool ocupadas, só
        // continuará quando houver vaga. Por isso é feito AQUI, fora da EDT.
        try (ObjectInputStream entrada = new ObjectInputStream(socket.getInputStream())) {
            while (true) {
                // Bloqueia até o servidor enviar uma Mensagem (a thread "dorme" sem gastar CPU).
                Mensagem mensagem = (Mensagem) entrada.readObject();
                LOG.fine("Recebido: " + mensagem);

                // Monta a linha no formato do roteiro: 27/04/2021 22:50 (apelido) - Mensagem
                exibir(DATA_HORA.format(LocalDateTime.now())
                        + " (" + mensagem.getApelido() + ") - " + mensagem.getTexto());
            }
        } catch (EOFException | SocketException e) {
            // Conexão terminou. Se fomos NÓS que pedimos para sair, é normal (ignora).
            // Caso contrário, o servidor caiu/fechou: é um erro (SEVERE) e avisamos o usuário.
            if (!encerrando.get()) {
                LOG.log(Level.SEVERE, "Conexão com o servidor perdida", e);
                conexaoPerdida();
            }
        } catch (IOException | ClassNotFoundException e) {
            if (!encerrando.get()) {
                LOG.log(Level.SEVERE, "Erro ao receber mensagem", e);
                conexaoPerdida();
            }
        } finally {
            // Libera quem espera em sair(): "a leitura terminou, o servidor fechou a conexão".
            leituraEncerrada.countDown();
        }
    }

    /**
     * Mostra uma linha na área de mensagens. Pode ser chamado de QUALQUER thread:
     * invokeLater agenda o bloco para rodar na EDT (única thread que pode alterar a tela).
     */
    private void exibir(String linha) {
        SwingUtilities.invokeLater(() -> {
            areaMensagens.append(linha + System.lineSeparator());
            // Rola automaticamente para a última mensagem (cursor no fim do texto).
            areaMensagens.setCaretPosition(areaMensagens.getDocument().getLength());
        });
    }

    /** Avisa que a conexão caiu e desabilita o envio (não adianta mais digitar). */
    private void conexaoPerdida() {
        exibir("*** Conexão com o servidor encerrada ***");
        SwingUtilities.invokeLater(() -> {
            campoTexto.setEnabled(false);
            botaoEnviar.setEnabled(false);
        });
    }

    // =====================================================================
    //  main(): ponto de entrada  (java -jar Cliente.jar <ip> <apelido>)
    // =====================================================================
    public static void main(String[] args) {
        Log.configurar(); // 1º: configura o logging

        // Validação dos argumentos de linha de comando: exige IP e apelido não vazios.
        if (args.length < 2 || args[0].trim().isEmpty() || args[1].trim().isEmpty()) {
            erroFatal("Uso: java -jar Cliente.jar <ip-do-servidor> <apelido>");
            return;
        }
        String ip = args[0].trim();      // args[0] = endereço IP do servidor
        String apelido = args[1].trim(); // args[1] = apelido do participante

        // Conecta ao servidor. new Socket() sem argumentos cria o socket ainda desconectado;
        // connect(..., timeout) tenta conectar com tempo limite (5 s).
        Socket socket = new Socket();
        try {
            LOG.info("Conectando a " + ip + ":" + PORTA + " como " + apelido);
            socket.connect(new InetSocketAddress(ip, PORTA), TIMEOUT_CONEXAO_MS);
            LOG.info("Conectado ao servidor");
        } catch (IOException e) {
            // Servidor desligado, IP errado, firewall... Registra o erro (SEVERE) e avisa o usuário.
            LOG.log(Level.SEVERE, "Não foi possível conectar a " + ip + ":" + PORTA, e);
            erroFatal("Não foi possível conectar ao servidor " + ip + ":" + PORTA);
            return;
        }

        // Cria e exibe a janela NA EDT (regra do Swing). invokeLater agenda o bloco para
        // a EDT executar e retorna imediatamente; a thread main então termina.
        SwingUtilities.invokeLater(() -> {
            try {
                new Cliente(apelido, socket).setVisible(true);
            } catch (IOException e) {
                LOG.log(Level.SEVERE, "Erro ao iniciar o cliente", e);
                try {
                    socket.close(); // não deixa o socket vazando se a janela não abriu
                } catch (IOException ex) {
                    LOG.log(Level.FINE, "Erro ao fechar socket", ex);
                }
                erroFatal("Erro ao iniciar o cliente: " + e.getMessage());
            }
        });
    }

    /**
     * Erro irrecuperável na inicialização: registra em SEVERE, mostra um diálogo ao
     * usuário (se houver ambiente gráfico) e encerra o programa com código 1.
     */
    private static void erroFatal(String mensagem) {
        LOG.severe(mensagem);
        SwingUtilities.invokeLater(() -> {
            // Em ambiente sem tela (headless) não dá para abrir diálogo; só encerra.
            if (!java.awt.GraphicsEnvironment.isHeadless()) {
                JOptionPane.showMessageDialog(null, mensagem, "Erro", JOptionPane.ERROR_MESSAGE);
            }
            System.exit(1); // código diferente de 0 = terminou com erro
        });
    }
}
