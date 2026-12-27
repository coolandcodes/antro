package demo;

import com.codedev.antro.compiler.frontend.Tokenizer;
import com.codedev.antro.compiler.frontend.ast.contracts.concerns.LexisException;
import com.codedev.antro.compiler.frontend.lexer.LexemeQueue;
import com.codedev.antro.compiler.frontend.lexer.Token;

import java.io.FileReader;
import java.io.BufferedReader;
import java.io.IOException;


 /**
  *
  * @author Ifeora Okechukwu
  * @version 0.0.1
  * 
  */

 
public class TokenizerDemo {

     public static void main(String[] args) {

          LexemeQueue sharedQueue = new LexemeQueue(10);

          Thread spawn = new Thread(() -> {
               while (!Thread.currentThread().isInterrupted()) {
                    try {
                         if (!sharedQueue.hasMoreTokens()) {
                              break;
                         }
                         Token t = sharedQueue.pullNextToken(true);
                         if (sharedQueue.isEOFToken(t)) {
                              break;
                         }
                         System.out.println("Token image: " + t.getImage() + "; Token line number: " + t.getLineNumber());
                    } catch (InterruptedException ex) {
                         Thread.currentThread().interrupt();
                         System.out.println("Spawned thread for tokenizer was interrupted. Exiting loop cleanly.");
                         break;
                    }
               }
          });

          /* @HINT: The consumer has to run before the tokenizer, or the tokenizer waits forever on a full queue */
          spawn.start();

          String path = args.length > 0 ? args[0] : "basic_program.antro";

          try (BufferedReader reader = new BufferedReader(new FileReader(path), 1000)) {
               new Tokenizer(reader, sharedQueue).FATAL_tokenize();
          } catch (LexisException e) {
               System.err.println("Failed to complete lexical analysis; reason: " + e.getMessage());
          } catch (IOException e) {
               System.err.println("Failed to read the antro source file: " + e.getMessage());
               spawn.interrupt();
          }

          try {
               spawn.join();
          } catch (InterruptedException exp) {
               Thread.currentThread().interrupt();
               System.err.println("Terminating program.... unable to wait for thread to complete.");
               
               // @NOTE: Cooperative cancellation instead of forceful termination
               spawn.interrupt();
          }
     
     }
  
}
