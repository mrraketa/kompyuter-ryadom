using System;
using System.IO;
using System.Text;
using System.Reflection;
using System.Threading;
class Probe {
 static BindingFlags flags=BindingFlags.NonPublic|BindingFlags.Public|BindingFlags.Static|BindingFlags.Instance;
 static object Field(object x,string n) {return x.GetType().GetField(n,flags).GetValue(x);}
 static object Run(object x,string n,params object[] args){Type t=x as Type??x.GetType();return t.GetMethod(n,flags).Invoke(x is Type?null:x,args);}
 static void Must(bool ok,string name){if(!ok) throw new Exception(name);}
 static Assembly a,h;
 static object Make(string name){return Activator.CreateInstance(a.GetType(name),true);}
 static object Decode(object v,byte[] bytes,bool isTile){
   var frm=Run(a.GetType(isTile?"Tiles":"Frame"),"Parse",(object)bytes);
   Must(frm!=null,"bad packet");
   Run(v,isTile?"OnTiles":"OnFrame",frm);
   return Field(Field(v,"Pres"),"pending");
 }

 static byte[] Packet(byte[] buf,int first,int len,bool av){
   var message=new byte[14+len];message[0]=(byte)(av?0xa6:0xa2);message[1]=1;
   message[6]=message[10]=1;message[7]=message[11]=64;message[9]=message[13]=180;
   Buffer.BlockCopy(buf,first,message,14,len);return message;
 }
 static System.Collections.Generic.List<byte[]> Feed(string file){
   byte[] d=File.ReadAllBytes(file);
   var frames=new System.Collections.Generic.List<byte[]>();
   if(file.EndsWith("ivf")){
    for(int i=32;i<d.Length;){int n=BitConverter.ToInt32(d,i);i+=12;frames.Add(Packet(d,i,n,true));i+=n;}
   }else{
    int at=0;
    for(int i=0;i<d.Length-5;i++)if(d[i]==0&&d[i+1]==0&&d[i+2]==0&&d[i+3]==1&&d[i+4]==9){
     if(i>at)frames.Add(Packet(d,at,i-at,false));at=i;
    }
    frames.Add(Packet(d,at,d.Length-at,false));
   }
   Must(frames.Count==12,"test sequence");return frames;
 }
 static long Shown(object keep){lock(keep)return (long)Field(keep,"N");}
 static void WaitForPaint(object keep,long n){
  var sw=System.Diagnostics.Stopwatch.StartNew();
  while(Shown(keep)==n && sw.ElapsedMilliseconds<800)Thread.Sleep(3);
  Must(Shown(keep)>n,"presenter did not deliver a frame");
 }
 static void Visible(object f){
   Must(f!=null && (int)Field(f,"W")==960 && (int)Field(f,"H")==540,"dimensions");
   byte[] buf=(byte[])Field(f,"Data"); int light=0,dark=0;
   for(int i=0;i<960*540;i++){int b=buf[4*i],g=buf[4*i+1],r=buf[4*i+2];if(r>185&&b>185&&g>185)light++;if(r>10&&r<45&&g>15&&g<45&&b>27&&b<58)dark++;}
   Must(light>3000&&dark>440000,"black/corrupted notice");
 }
 [STAThread]static void Main(){
   Console.WriteLine("Probe PID "+System.Diagnostics.Process.GetCurrentProcess().Id);
   a=Assembly.Load(File.ReadAllBytes("viewer.bin"));h=Assembly.Load(File.ReadAllBytes("host.bin"));
   Must((int)a.GetType("Program").GetField("Version",flags).GetRawConstantValue()==31,"viewer");
   Must((int)h.GetType("PhoneCast.Upd").GetField("Version",flags).GetRawConstantValue()==24,"host");
   byte[] msg=(byte[])h.GetType("PhoneCast.Grab").GetProperty("PausePacket",flags).GetValue(null,null);
   object vv=Make("VideoPipe");for(int k=0;k<10;k++)Visible(Decode(vv,msg,true));
   Console.WriteLine("PC 24 -> laptop 31: 10/10 decoded notices, background and text pixels OK");
   foreach(string file in new string[]{"frame.h264","frame.ivf"}){

    var frames=Feed(file);
    object v=Make("VideoPipe"), presenter=Field(v,"Pres"), keep=Make("SelfTest+Keep");
    presenter.GetType().GetField("Target",flags).SetValue(presenter,keep);
    Run(presenter,"Start");
    try{
     Run(v,"OnVideoOpen");
     for(int i=0;i<5;i++){Decode(v,frames[i],false);Thread.Sleep(15);}
     Must(Shown(keep)>0,"decoder missing");
     for(int cycle=0;cycle<3;cycle++){
      long n=Shown(keep);
      Decode(v,msg,true);WaitForPaint(keep,n);
      lock(keep){
       Must((int)Field(keep,"W")==960 && (int)Field(keep,"H")==540 && !(bool)Field(keep,"IsNv12"),"no notice");
       byte[] pixels=(byte[])Field(keep,"Bgra"); int white=0;
       for(int i=0;i<pixels.Length;i+=4) if(pixels[i]>210 && pixels[i+1]>210 && pixels[i+2]>210)white++;
       Must(white>2300,"no text");
      }
      var seen=new System.Collections.Generic.HashSet<string>();
      using(var hash=System.Security.Cryptography.SHA256.Create()){
       foreach(byte[] frame in frames){
        n=Shown(keep);Decode(v,frame,false);WaitForPaint(keep,n);
        lock(keep){
         Must((int)Field(keep,"W")==320 && (int)Field(keep,"H")==180 && (bool)Field(keep,"IsNv12"),"no picture");
         seen.Add(Convert.ToBase64String(hash.ComputeHash((byte[])Field(keep,"Bgra"))));
        }
       }
      }
      Must(seen.Count==frames.Count,"image frozen");
      Console.WriteLine(file+" "+(cycle+1)+" distinct presented frames="+seen.Count+"/12");
     }
    }finally{Run(v,"OnVideoFinished");Run(presenter,"Stop");}
   }
 }
}
