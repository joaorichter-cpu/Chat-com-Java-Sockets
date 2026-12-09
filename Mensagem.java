package chat;

import java.io.Serializable;

/*
 * =====================================================================================
 *  CLASSE Mensagem  (DTO - Data Transfer Object)
 * =====================================================================================
 *
 *  PAPEL NO SISTEMA
 *  ----------------
 *  É o "envelope" que viaja pela rede entre CLIENTE e SERVIDOR (nos dois sentidos).
 *  Tudo o que os dois lados trocam é um objeto desta classe:
 *
 *      Cliente  --Mensagem(ENTRAR/TEXTO/SAIR)-->  Servidor (Participante)
 *      Servidor (ServicoMensagem) --Mensagem--> Cliente
 *
 *  O QUE É UM DTO?
 *  ---------------
 *  Data Transfer Object: uma classe "burra", só com dados (atributos privados) e
 *  getters/setters. Ela NÃO tem lógica de negócio; serve apenas para transportar
 *  informação de um lugar para outro.
 *
 *  POR QUE Serializable?
 *  ---------------------
 *  O roteiro exige que o OBJETO INTEIRO seja serializado (não é permitido enviar os
 *  atributos um a um). Serializar = transformar o objeto em uma sequência de bytes para
 *  poder gravar/enviar; desserializar = reconstruir o objeto do outro lado.
 *  Para o Java aceitar isso, a classe precisa implementar a interface "marcadora"
 *  java.io.Serializable (ela não tem métodos, apenas autoriza a serialização).
 *
 *      Quem envia:   ObjectOutputStream.writeObject(mensagem)
 *      Quem recebe:  (Mensagem) ObjectInputStream.readObject()
 *
 *  IMPORTANTE: a classe Mensagem precisa existir IGUAL (mesmo pacote "chat", mesmo
 *  nome, mesmo serialVersionUID) no Servidor.jar e no Cliente.jar, senão o
 *  readObject() falha com ClassNotFoundException / InvalidClassException.
 * =====================================================================================
 */
public class Mensagem implements Serializable {

    /*
     * Número de versão da classe para a serialização. Se o servidor e o cliente tiverem
     * versões diferentes da classe com números diferentes, o Java recusa a leitura.
     * Fixamos em 1L para não depender de um valor calculado automaticamente.
     */
    private static final long serialVersionUID = 1L;

    /*
     * Texto especial que o cliente envia ao fechar a janela. O servidor, ao receber isto,
     * encerra a tarefa Participante daquele cliente (exigência do roteiro: "##sair##").
     * É "public static final" (constante) para ser usada em Cliente e em Participante sem
     * risco de digitar errado em um dos lados.
     */
    public static final String TEXTO_SAIR = "##sair##";

    /*
     * Tipos de comando possíveis (exigência do roteiro: enum com ENTRAR, SAIR e TEXTO).
     *   ENTRAR -> o cliente acabou de se conectar e informa o seu apelido.
     *   TEXTO  -> uma mensagem normal digitada pelo usuário.
     *   SAIR   -> o cliente está se desconectando.
     * Um enum garante que só estes três valores existam (mais seguro que usar String/int).
     * Enums também são serializáveis automaticamente.
     */
    public enum Comando {
        ENTRAR, SAIR, TEXTO
    }

    // ---- Atributos exigidos pelo roteiro: comando, apelido (emissor) e texto ----
    private Comando comando; // o que esta mensagem representa
    private String apelido;  // quem enviou (o "emissor")
    private String texto;    // o conteúdo da mensagem

    /** Construtor vazio: comum em DTOs (permite criar o objeto e preencher com os setters). */
    public Mensagem() {
    }

    /** Construtor completo: forma mais prática de criar a mensagem já preenchida. */
    public Mensagem(Comando comando, String apelido, String texto) {
        this.comando = comando;
        this.apelido = apelido;
        this.texto = texto;
    }

    // ---- Getters e setters: o acesso aos atributos privados (encapsulamento) ----

    public Comando getComando() {
        return comando;
    }

    public void setComando(Comando comando) {
        this.comando = comando;
    }

    public String getApelido() {
        return apelido;
    }

    public void setApelido(String apelido) {
        this.apelido = apelido;
    }

    public String getTexto() {
        return texto;
    }

    public void setTexto(String texto) {
        this.texto = texto;
    }

    /**
     * Representação em texto do objeto. Usada somente nos logs (ex.: ao imprimir
     * "Recebido: Mensagem[TEXTO, apelido=ana, texto=oi]"), o que ajuda muito a depurar.
     */
    @Override
    public String toString() {
        return "Mensagem[" + comando + ", apelido=" + apelido + ", texto=" + texto + "]";
    }
}
