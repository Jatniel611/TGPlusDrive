/** @type {import('tailwindcss').Config} */
module.exports = {
  darkMode: 'class',
  content: ['./src/renderer/index.html', './src/renderer/src/**/*.{ts,tsx}'],
  theme: {
    extend: {
      colors: {
        gd: {
          // El acento se resuelve por variables CSS para permitir paletas
          // (azul, negro, morado, rosado, verde) sin recargar la app.
          blue: 'rgb(var(--gd-accent) / <alpha-value>)',
          blueSoft: 'rgb(var(--gd-accent-soft) / <alpha-value>)',
          blueDark: 'rgb(var(--gd-accent-dark) / <alpha-value>)',
          bg: '#f8fafd',
          surface: '#ffffff',
          hover: '#f1f3f4',
          text: '#1f1f1f',
          muted: '#444746'
        }
      },
      fontFamily: {
        sans: [
          'Segoe UI',
          'Roboto',
          'Helvetica Neue',
          'Arial',
          'system-ui',
          'sans-serif'
        ]
      },
      boxShadow: {
        card: '0 1px 2px 0 rgba(60,64,67,.3), 0 1px 3px 1px rgba(60,64,67,.15)'
      }
    }
  },
  plugins: []
}
