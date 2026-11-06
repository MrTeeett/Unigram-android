package org.telegram.messenger;
import javax.crypto.*;
import javax.crypto.spec.*;
public class Utilities {
 public static void aesCtrDecryptionByteArray(byte[] bytes, byte[] key, byte[] iv, int offset, long length, int fileOffset) {
  try {
   long counter=(fileOffset / 16);
   for(int i=15;i>=12;i--) { iv[i]=(byte)counter;counter>>>=8; }
   Cipher cipher=Cipher.getInstance("AES/CTR/NoPadding");
   cipher.init(Cipher.DECRYPT_MODE,new SecretKeySpec(key,"AES"),new IvParameterSpec(iv));
   if(fileOffset%16!=0) cipher.update(new byte[fileOffset%16]);
   byte[] output=cipher.doFinal(bytes,offset,(int)length);System.arraycopy(output,0,bytes,offset,output.length);
  } catch(Exception e) { throw new RuntimeException(e); }
 }
}
