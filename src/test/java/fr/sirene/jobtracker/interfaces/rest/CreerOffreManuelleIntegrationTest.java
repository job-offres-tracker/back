package fr.sirene.jobtracker.interfaces.rest;

import fr.sirene.jobtracker.application.port.commune.RechercheCommunePort;
import fr.sirene.jobtracker.application.port.offre.ExtractionOffreIAPort;
import fr.sirene.jobtracker.application.port.offre.GenerationLettreMotivationPort;
import fr.sirene.jobtracker.application.port.offre.GeocodageAdressePort;
import fr.sirene.jobtracker.application.port.offre.OffreEmploiApiPort;
import fr.sirene.jobtracker.application.port.offre.RecuperationPageOffrePort;
import fr.sirene.jobtracker.infrastructure.persistence.CandidatureJpaRepository;
import fr.sirene.jobtracker.infrastructure.persistence.LieuJpaRepository;
import fr.sirene.jobtracker.infrastructure.persistence.OffreJpaRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import jakarta.inject.Inject;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "jobtracker.sync.cron=-")
@AutoConfigureMockMvc
@Testcontainers
class CreerOffreManuelleIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:15");

    // Appels externes : tous moqués, seule la base est réelle.
    @MockitoBean
    private ExtractionOffreIAPort extractionOffreIAPort;
    @MockitoBean
    private GenerationLettreMotivationPort generationLettreMotivationPort;
    @MockitoBean
    private OffreEmploiApiPort offreEmploiApiPort;
    @MockitoBean
    private GeocodageAdressePort geocodageAdressePort;
    @MockitoBean
    private RechercheCommunePort rechercheCommunePort;
    @MockitoBean
    private RecuperationPageOffrePort recuperationPageOffrePort;

    @Inject
    private MockMvc mockMvc;

    @Inject
    private OffreJpaRepository offreJpaRepository;

    @Inject
    private LieuJpaRepository lieuJpaRepository;

    @Inject
    private CandidatureJpaRepository candidatureJpaRepository;

    @Inject
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void viderLesTables() {
        jdbcTemplate.execute("TRUNCATE TABLE candidature, offre, lieu RESTART IDENTITY CASCADE");
    }

    @Test
    void cree_une_offre_minimale_avec_les_valeurs_par_defaut_et_la_persiste_en_base() throws Exception {
        mockMvc.perform(post("/api/v1/offres")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"intitule": "Développeur Java"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.idExterne").value(startsWith("MANUEL-")))
                .andExpect(jsonPath("$.provenance").value("MANUELLE"))
                .andExpect(jsonPath("$.etat").value("NON_LU"));

        assertThat(offreJpaRepository.findAll()).singleElement().satisfies(offre -> {
            assertThat(offre.getIdExterne()).startsWith("MANUEL-");
            assertThat(offre.getIntitule()).isEqualTo("Développeur Java");
            assertThat(offre.getProvenance()).isEqualTo("MANUELLE");
        });
    }

    @Test
    void reutilise_le_meme_lieu_pour_deux_offres_aux_memes_coordonnees() throws Exception {
        String corps = """
                {"intitule": "Offre %s",
                 "lieu": {"libelle": "Nantes", "codeCommune": "44109",
                          "latitude": 47.2184, "longitude": -1.5536, "adresse": "1 rue de la Paix"}}
                """;

        for (String suffixe : new String[]{"A", "B"}) {
            mockMvc.perform(post("/api/v1/offres")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(corps.formatted(suffixe)))
                    .andExpect(status().isCreated());
        }

        assertThat(offreJpaRepository.count()).isEqualTo(2);
        assertThat(lieuJpaRepository.count()).isEqualTo(1);
    }

    @Test
    void retourne_409_et_ne_modifie_pas_la_base_quand_l_id_externe_existe_deja() throws Exception {
        mockMvc.perform(post("/api/v1/offres")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"idExterne": "DOUBLON-1", "intitule": "Première version"}
                                """))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/v1/offres")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"idExterne": "DOUBLON-1", "intitule": "Seconde version"}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.title").value("Offre déjà existante"));

        assertThat(offreJpaRepository.findAll()).singleElement()
                .satisfies(offre -> assertThat(offre.getIntitule()).isEqualTo("Première version"));
    }

    @Test
    void retourne_400_et_ne_persiste_rien_quand_l_intitule_est_vide() throws Exception {
        mockMvc.perform(post("/api/v1/offres")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"intitule": "  "}
                                """))
                .andExpect(status().isBadRequest());

        assertThat(offreJpaRepository.count()).isZero();
    }

    @Test
    void cree_une_candidature_quand_l_offre_est_saisie_a_l_etat_postule() throws Exception {
        mockMvc.perform(post("/api/v1/offres")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"idExterne": "POSTULEE-1", "intitule": "Déjà postulée", "etat": "POSTULE"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.etat").value("POSTULE"));

        assertThat(candidatureJpaRepository.existsByOffreIdExterne("POSTULEE-1")).isTrue();
    }

    @Test
    void relit_l_offre_creee_depuis_la_base_par_son_id_externe() throws Exception {
        mockMvc.perform(post("/api/v1/offres")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"idExterne": "RELECTURE-1", "intitule": "Relue", "entreprise": "Acme SAS"}
                                """))
                .andExpect(status().isCreated());

        mockMvc.perform(get("/api/v1/offres/RELECTURE-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.intitule").value("Relue"))
                .andExpect(jsonPath("$.entreprise").value("Acme SAS"));
    }
}
