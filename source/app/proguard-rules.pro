# Sem ofuscacao: a ponte JS e chamada por nome.
-keep class com.mutacanegocio.app.** { *; }

# Ponte SIM independente, exposta ao JavaScript como MutacaSIM.
-keep class com.mutacanegocio.app.MutacaSimBridge { *; }
