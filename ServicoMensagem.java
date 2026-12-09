package chat;

import java.io.IOException;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

/*
 * =====================================================================================
 *  CLASSE ServicoMensagem  (tarefa Runnable executada pelo "fofoqueiro")
 * =====================================================================================
 *
 *  PAPEL NO SISTEMA
 *  ----------------
 *  Representa a tarefa "enviar UMA mensagem para TODOS os participantes".
 *  Cada vez que um Participante recebe uma mensagem do seu cliente, é criado um novo
 *  ServicoMensagem e entregue ao fofoqueiro (SingleThreadExecutor), que o executa.
 *
 *  EM QUAL THREAD ESTE CÓDIGO RODA?
 *  --------------------------------
 *  Sempre na thread única do fofoqueiro ("fofoqueiro-1"). Nunca nas threads dos
 *  participantes. Por isso não há duas mensagens sendo enviadas ao mesmo tempo.
 *
 *  O QUE ESTA TAREFA FAZ
 *  ---------------------
 *   1) Registra no log do servidor (nível FINE):  (apelido) - texto
 *   2) Percorre a lista de participantes e escreve a mensagem para cada um, inclusive
 *      para quem a enviou (exigência do roteiro).
 *   3) Se o envio para algum participante falhar (cliente caiu), remove-o da lista e
 *      fecha a conexão dele, sem atrapalhar o envio aos demais.
 *
 *  SINCRONIZAÇÃO ("livre de erros de sincronização")
 *  -------------------------------------------------
 *  A lista é uma CopyOnWriteArrayList (ver Servidor). Ao percorrê-la com for-each, o
 *  Java usa um "retrato" da lista no momento em que o laço começou. Então:
 *    - se alguém ENTRAR durante o envio, ele só receberá as próximas mensagens;
 *    - se alguém SAIR durante o envio, o laço não quebra (sem ConcurrentModificationException);
 *    - podemos até remover elementos de dentro do próprio laço com segurança.
 * =====================================================================================
 */
public class ServicoMensagem implements Runnable {

    private static final Logger LOG = Logger.getLogger(ServicoMensagem.class.getName());

    // A mensagem a ser distribuída e a lista (compartilhada) de destinatários.
    // "final": são atribuídas uma única vez no construtor e nunca mudam (objeto imutável
    // quanto às referências, o que ajuda a evitar problemas entre threads).
    private final Mensagem mensagem;
    private final List<Participante> participantes;

    /**
     * Construtor chamado por Servidor.distribuir(), na thread do Participante que recebeu
     * a mensagem. Apenas guarda os dados; o trabalho de verdade acontece em run().
     */
    public ServicoMensagem(Mensagem mensagem, List<Participante> participantes) {
        this.mensagem = mensagem;
        this.participantes = participantes;
    }

    /** Executado pelo fofoqueiro. */
    @Override
    public void run() {
        // Log exigido pelo roteiro. Com o formato configurado em Log.java, a saída fica:
        //   27/04/2021 22:50 FINE (apelido do remetente) - Mensagem
        LOG.fine("(" + mensagem.getApelido() + ") - " + mensagem.getTexto());

        // Percorre TODOS os participantes conectados (inclusive o remetente).
        for (Participante participante : participantes) {
            try {
                // Escreve o objeto Mensagem no socket daquele participante.
                participante.enviar(mensagem);
            } catch (IOException e) {
                // Falha ao escrever = o cliente provavelmente caiu. Tratamos aqui mesmo:
                LOG.log(Level.WARNING, "Falha ao enviar para " + participante + "; removendo", e);
                participantes.remove(participante); // seguro: CopyOnWriteArrayList
                participante.fechar();              // fecha o socket (destrava a thread dele)
            }
        }
    }
}
