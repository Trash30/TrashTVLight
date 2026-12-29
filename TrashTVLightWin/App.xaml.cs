using System.Threading;
using System.Windows;

namespace TrashTVLight
{
    public partial class App : Application
    {
        Mutex single;

        protected override void OnStartup(StartupEventArgs e)
        {
            base.OnStartup(e);
            // Une seule fenêtre : deux lectures en parallèle dépassent souvent la limite de l'abonnement
            single = new Mutex(true, "TrashTVLight" + (System.Environment.GetEnvironmentVariable("TTL_DATA") ?? "").GetHashCode(), out bool first);
            if (!first) { MessageBox.Show("TrashTV Light est déjà ouvert."); Shutdown(); return; }
            DispatcherUnhandledException += (_, a) =>
            {
                MessageBox.Show("Erreur inattendue : " + a.Exception.GetType().Name, "TrashTV Light");
                a.Handled = true;
            };
            new MainWindow().Show();
        }
    }
}
