using System;
using System.IO;
using System.Threading;
class Stub {
    static void Main(string[] args){
        bool av=String.Join(" ",args).Contains("av1_nvenc");
        string mode=File.ReadAllText("mode").Trim();
        File.AppendAllText("attempts",mode+(av?" AV1":" H264")+"\n");
        if (mode=="down" || (mode=="failav" && av)) return;
        if (mode=="hang" || (mode=="hangav" && av)) { Thread.Sleep(14000); return; }
        Stream s=Console.OpenStandardOutput();
        if(av) { byte[] head=new byte[32]; System.Text.Encoding.ASCII.GetBytes("DKIF").CopyTo(head,0);s.Write(head,0,32); }
        for(int i=0;i<280;i++){
            if (i==5 && mode=="stall") {Thread.Sleep(14000); return;}
            byte[] data=av ? new byte[]{3,0,0,0,0,0,0,0,0,0,0,0,10,1,1}:new byte[]{0,0,0,1,101,55,14,64,23};
            try { s.Write(data,0,data.Length);s.Flush(); } catch(IOException){return;}
            Thread.Sleep(35);
        }
    }
}
