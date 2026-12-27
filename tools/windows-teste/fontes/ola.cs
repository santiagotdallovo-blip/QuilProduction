// .NET para os testes do Quil: compilado com o csc do .NET Framework 4 (qualquer processador).
class Ola { static int Main() { System.Console.WriteLine("QUIL-NET " + System.Environment.Version + " " + (System.IntPtr.Size * 8)); System.IO.File.WriteAllText("resultado-net.txt", "gravado pelo .NET"); return 5; } }
