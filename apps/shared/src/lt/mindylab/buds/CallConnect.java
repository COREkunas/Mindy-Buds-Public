package lt.mindylab.buds;
import java.io.*;
/** Retry only the initial socket connection. Never replay a command. */
final class CallConnect {
    interface Factory<T>{T create()throws IOException;}
    interface Dial<T>{void connect(T connection)throws IOException;}
    interface Cancel{boolean stopped();}
    static <T extends Closeable> T open(Factory<T> factory,Dial<T> dial,Cancel cancel)throws Exception{
        for(int i=0;i<3;i++){
            if(i!=0)Thread.sleep(i*200L);
            if(cancel.stopped())throw new InterruptedIOException("Connection cancelled");
            T s=null;
            boolean success=false;
            try{
                s=factory.create();
                if(cancel.stopped())throw new InterruptedIOException("Connection cancelled");
                dial.connect(s);
                if(cancel.stopped())throw new InterruptedIOException("Connection cancelled");
                success=true;
                return s;
            }catch(IOException e){
                if(i==2||cancel.stopped())throw e;
            }finally{
                if(!success&&s!=null)try{s.close();}catch(IOException ignored){}
            }
        }
        throw new IOException("Bluetooth unavailable");
    }
}
